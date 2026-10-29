package com.ledgerflow.outbox;

import com.ledgerflow.events.Topics;
import com.ledgerflow.outbox.testapp.OutboxTestApplication;
import com.ledgerflow.outbox.testapp.OutboxTestApplication.WidgetService;
import com.ledgerflow.testsupport.Containers;
import com.ledgerflow.testsupport.KafkaTestSupport;
import io.micrometer.core.instrument.MeterRegistry;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** The real background relay: a commit is published within milliseconds thanks to the after-commit nudge. */
@SpringBootTest(classes = OutboxTestApplication.class, properties = {
        "ledgerflow.outbox.relay.enabled=true",
        "ledgerflow.outbox.relay.poll-interval=30s" // long poll: only the nudge can make this test pass quickly
})
@Import(OutboxBackgroundRelayIT.Metrics.class)
class OutboxBackgroundRelayIT {

    @TestConfiguration
    static class Metrics {
        @Bean
        MeterRegistry meterRegistry() {
            return new SimpleMeterRegistry();
        }
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry registry) {
        Containers.registerDatabase(registry, "outbox_bg");
        Containers.registerKafka(registry);
    }

    @Autowired WidgetService widgets;
    @Autowired OutboxRelay relay;
    @Autowired MeterRegistry meters;

    @Test
    void commitWakesTheRelayImmediately() {
        assertThat(relay.isRunning()).isTrue();
        try (KafkaConsumer<String, String> consumer =
                     KafkaTestSupport.consumer(Containers.redpanda().getBootstrapServers(), List.of(Topics.INVENTORY_EVENTS))) {
            UUID order = UUID.randomUUID();
            long start = System.nanoTime();
            widgets.change(order, 1, false);
            var got = KafkaTestSupport.await(consumer, r -> r.key().equals(order.toString()), 1, Duration.ofSeconds(10));
            long ms = Duration.ofNanos(System.nanoTime() - start).toMillis();
            assertThat(got).hasSize(1);
            assertThat(ms).as("published well before the 30 s poll").isLessThan(8_000);
        }
        assertThat(meters.get("ledgerflow.outbox.published").counter().count()).isGreaterThanOrEqualTo(1);
        assertThat(meters.get("ledgerflow.outbox.pending").gauge().value()).isGreaterThanOrEqualTo(0);
    }
}
