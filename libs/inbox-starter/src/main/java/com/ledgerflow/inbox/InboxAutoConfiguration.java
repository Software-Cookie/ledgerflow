package com.ledgerflow.inbox;

import com.ledgerflow.events.Topics;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration;
import org.springframework.boot.autoconfigure.kafka.KafkaAutoConfiguration;
import org.springframework.boot.autoconfigure.kafka.KafkaProperties;
import org.springframework.boot.autoconfigure.orm.jpa.HibernateJpaAutoConfiguration;
import org.springframework.boot.autoconfigure.transaction.TransactionAutoConfiguration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.core.DefaultKafkaConsumerFactory;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaAdmin;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.core.MicrometerConsumerListener;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;
import java.time.Clock;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Auto-configuration for consumers. Add {@code libs:inbox-starter}, set {@code ledgerflow.consumer.topics}. */
@AutoConfiguration(after = {DataSourceAutoConfiguration.class, HibernateJpaAutoConfiguration.class,
        TransactionAutoConfiguration.class, KafkaAutoConfiguration.class},
        afterName = "com.ledgerflow.outbox.OutboxAutoConfiguration")
@ConditionalOnBean(DataSource.class)
@ConditionalOnProperty(prefix = "ledgerflow.consumer", name = "enabled", havingValue = "true", matchIfMissing = true)
@EnableConfigurationProperties(ConsumerProperties.class)
public class InboxAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    public Clock ledgerflowClock() {
        return Clock.systemUTC();
    }

    @Bean
    public ConsumerName ledgerflowConsumerName(ConsumerProperties properties,
                                               @Value("${spring.application.name:ledgerflow}") String appName) {
        return new ConsumerName(properties.getName() == null || properties.getName().isBlank() ? appName : properties.getName());
    }

    @Bean
    public Inbox inbox(JdbcTemplate jdbc, Clock clock) {
        return new Inbox(jdbc, clock);
    }

    @Bean
    public ConsumerFactory<String, String> ledgerflowConsumerFactory(KafkaProperties kafkaProperties,
                                                                     ObjectProvider<MeterRegistry> meters) {
        Map<String, Object> config = new HashMap<>(kafkaProperties.buildConsumerProperties(null));
        config.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
        config.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
        config.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, false);
        config.putIfAbsent(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        config.putIfAbsent(ConsumerConfig.MAX_POLL_RECORDS_CONFIG, 100);
        config.put(ConsumerConfig.ISOLATION_LEVEL_CONFIG, "read_committed");
        // A killed pod keeps its partitions until the broker notices it is gone. 10 s instead of the 45 s default
        // makes failover (and chaos tests) fast; heartbeats every 3 s keep healthy consumers in the group.
        config.putIfAbsent(ConsumerConfig.SESSION_TIMEOUT_MS_CONFIG, 10_000);
        config.putIfAbsent(ConsumerConfig.HEARTBEAT_INTERVAL_MS_CONFIG, 3_000);
        DefaultKafkaConsumerFactory<String, String> factory = new DefaultKafkaConsumerFactory<>(config);
        MeterRegistry registry = meters.getIfAvailable();
        if (registry != null) {
            factory.addListener(new MicrometerConsumerListener<>(registry)); // exposes consumer lag metrics
        }
        return factory;
    }

    @Bean
    public KafkaTemplate<String, String> retryKafkaTemplate(KafkaProperties kafkaProperties) {
        Map<String, Object> config = new HashMap<>(kafkaProperties.buildProducerProperties(null));
        config.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class);
        config.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, StringSerializer.class);
        config.put(ProducerConfig.ACKS_CONFIG, "all");
        config.put(ProducerConfig.ENABLE_IDEMPOTENCE_CONFIG, true);
        config.put(ProducerConfig.MAX_BLOCK_MS_CONFIG, 5_000);
        config.put(ProducerConfig.CLIENT_ID_CONFIG, "retry-router");
        return new KafkaTemplate<>(new DefaultKafkaProducerFactory<>(config));
    }

    @Bean
    public RetryRouter retryRouter(KafkaTemplate<String, String> retryKafkaTemplate, ConsumerName name,
                                   ConsumerProperties properties, Clock clock, ObjectProvider<MeterRegistry> meters) {
        return new RetryRouter(retryKafkaTemplate, name.value(), properties.getRetryDelays(), clock,
                meters.getIfAvailable(SimpleMeterRegistry::new));
    }

    @Bean
    public EventDispatcher eventDispatcher(List<EventHandler> handlers, Inbox inbox, PlatformTransactionManager txManager,
                                           ConsumerName name, ObjectProvider<MeterRegistry> meters) {
        return new EventDispatcher(handlers, inbox, new TransactionTemplate(txManager), name.value(),
                meters.getIfAvailable(SimpleMeterRegistry::new));
    }

    @Bean
    public DeadLetterStore deadLetterStore(JdbcTemplate jdbc, RetryRouter router, ConsumerName name, Clock clock,
                                           ObjectProvider<MeterRegistry> meters) {
        return new DeadLetterStore(jdbc, router, name.value(), clock, meters.getIfAvailable(SimpleMeterRegistry::new));
    }

    @Bean
    public ConsumerContainers consumerContainers(ConsumerFactory<String, String> ledgerflowConsumerFactory,
                                                 ConsumerProperties properties, ConsumerName name,
                                                 EventDispatcher dispatcher, RetryRouter router,
                                                 DeadLetterStore deadLetters, Inbox inbox, Clock clock) {
        return new ConsumerContainers(ledgerflowConsumerFactory, properties, name.value(),
                new RecordProcessor(dispatcher, router, clock), deadLetters, inbox);
    }

    @Bean
    public KafkaAdmin.NewTopics ledgerflowRetryTopics(ConsumerProperties properties, ConsumerName name) {
        List<NewTopic> topics = new ArrayList<>();
        for (int level = 1; level <= properties.getRetryDelays().size(); level++) {
            topics.add(TopicBuilder.name(Topics.retry(name.value(), level)).partitions(properties.getRetryTopicPartitions()).replicas(1).build());
        }
        topics.add(TopicBuilder.name(Topics.deadLetter(name.value())).partitions(1).replicas(1).build());
        return new KafkaAdmin.NewTopics(topics.toArray(NewTopic[]::new));
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
    @ConditionalOnClass(name = "org.springframework.web.bind.annotation.RestController")
    static class AdminApi {
        @Bean
        public DeadLetterController deadLetterController(DeadLetterStore store) {
            return new DeadLetterController(store);
        }
    }

    /** The resolved consumer name (consumer group + inbox key). */
    public record ConsumerName(String value) {
    }
}
