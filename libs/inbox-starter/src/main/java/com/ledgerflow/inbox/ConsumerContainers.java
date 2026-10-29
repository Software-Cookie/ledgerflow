package com.ledgerflow.inbox;

import com.ledgerflow.events.Topics;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.listener.AcknowledgingMessageListener;
import org.springframework.kafka.listener.ConcurrentMessageListenerContainer;
import org.springframework.kafka.listener.ContainerProperties;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.util.backoff.FixedBackOff;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Builds and runs the listener containers of one consumer:
 * main topics, one container per retry level (so a 60 s pause never blocks the 1 s level), and the DLQ store.
 *
 * <p>Offsets are committed manually after the record was processed or durably forwarded
 * ({@code MANUAL_IMMEDIATE}), never before: a crash mid-processing means redelivery, not loss.</p>
 */
public class ConsumerContainers implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(ConsumerContainers.class);

    private final ConsumerFactory<String, String> consumerFactory;
    private final ConsumerProperties properties;
    private final String consumer;
    private final RecordProcessor processor;
    private final DeadLetterStore deadLetters;
    private final Inbox inbox;
    private final List<ConcurrentMessageListenerContainer<String, String>> containers = new ArrayList<>();
    private ScheduledExecutorService maintenance;
    private volatile boolean running;

    public ConsumerContainers(ConsumerFactory<String, String> consumerFactory, ConsumerProperties properties,
                              String consumer, RecordProcessor processor, DeadLetterStore deadLetters, Inbox inbox) {
        this.consumerFactory = consumerFactory;
        this.properties = properties;
        this.consumer = consumer;
        this.processor = processor;
        this.deadLetters = deadLetters;
        this.inbox = inbox;
    }

    @Override
    public synchronized void start() {
        if (running) {
            return;
        }
        if (!properties.isListenersEnabled()) {
            running = true;
            log.info("Consumer '{}': listeners disabled by configuration", consumer);
            return;
        }
        if (!properties.getTopics().isEmpty()) {
            containers.add(container(consumer + "-main", consumer, properties.getConcurrency(),
                    processor::onMain, properties.getTopics().toArray(String[]::new)));
        }
        for (int level = 1; level <= properties.getRetryDelays().size(); level++) {
            int lvl = level;
            containers.add(container(consumer + "-retry-" + lvl, consumer + "-retry-" + lvl, 1,
                    (record, ack) -> processor.onRetry(lvl, record, ack), Topics.retry(consumer, lvl)));
        }
        containers.add(container(consumer + "-dlq", consumer + "-dlq", 1, (record, ack) -> {
            deadLetters.store(record);
            ack.acknowledge();
        }, Topics.deadLetter(consumer)));
        containers.forEach(ConcurrentMessageListenerContainer::start);

        maintenance = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, consumer + "-inbox-cleanup");
            t.setDaemon(true);
            return t;
        });
        maintenance.scheduleWithFixedDelay(this::cleanup, 1, 60, TimeUnit.MINUTES);
        running = true;
        log.info("Consumer '{}' started on {} with retry delays {}", consumer, properties.getTopics(), properties.getRetryDelays());
    }

    private ConcurrentMessageListenerContainer<String, String> container(
            String beanName, String groupId, int concurrency, AcknowledgingMessageListener<String, String> listener,
            String... topics) {
        ContainerProperties cp = new ContainerProperties(topics);
        cp.setGroupId(groupId);
        cp.setAckMode(ContainerProperties.AckMode.MANUAL_IMMEDIATE);
        cp.setMessageListener(listener);
        cp.setShutdownTimeout(Duration.ofSeconds(10).toMillis());
        ConcurrentMessageListenerContainer<String, String> c = new ConcurrentMessageListenerContainer<>(consumerFactory, cp);
        c.setConcurrency(concurrency);
        c.setBeanName(beanName);
        // Infrastructure failure (DB or Kafka down while forwarding): retry the same record every second, forever.
        // Never skip it - skipping would be data loss.
        c.setCommonErrorHandler(new DefaultErrorHandler(new FixedBackOff(1_000, FixedBackOff.UNLIMITED_ATTEMPTS)));
        return c;
    }

    private void cleanup() {
        try {
            int n = inbox.cleanup(properties.getInboxRetention());
            if (n > 0) {
                log.info("Inbox cleanup removed {} processed_event rows", n);
            }
        } catch (RuntimeException e) {
            log.warn("Inbox cleanup failed: {}", e.getMessage());
        }
    }

    @Override
    public synchronized void stop() {
        containers.forEach(ConcurrentMessageListenerContainer::stop);
        containers.clear();
        if (maintenance != null) {
            maintenance.shutdownNow();
        }
        running = false;
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    @Override
    public int getPhase() {
        return Integer.MAX_VALUE - 200;
    }
}
