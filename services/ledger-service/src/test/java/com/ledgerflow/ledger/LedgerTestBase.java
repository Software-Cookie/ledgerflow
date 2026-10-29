package com.ledgerflow.ledger;

import com.ledgerflow.events.internal.ReconciliationSnapshots.OrderSnapshot;
import com.ledgerflow.events.internal.ReconciliationSnapshots.PaymentSnapshot;
import com.ledgerflow.ledger.application.SnapshotSources;
import com.ledgerflow.testsupport.Containers;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Shared Spring context (cached across test classes) on a real Postgres + Redpanda. Every class must use the same
 * configuration: two live contexts in one consumer group would split the partitions between two databases.
 */
@SpringBootTest(properties = {
        "ledgerflow.ledger.reconciliation.enabled=false",
        "ledgerflow.ledger.reconciliation.grace=PT0S"
})
@AutoConfigureMockMvc
@Import(LedgerTestBase.FakeSnapshotsConfig.class)
public abstract class LedgerTestBase {

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry registry) {
        Containers.registerDatabase(registry, "ledger");
        Containers.registerKafka(registry);
    }

    /** In-memory stand-ins for order-service and payment-service snapshots. */
    public static class FakeSnapshots implements SnapshotSources.Orders, SnapshotSources.Payments {
        public final List<OrderSnapshot> orders = new CopyOnWriteArrayList<>();
        public final List<PaymentSnapshot> payments = new CopyOnWriteArrayList<>();
        public volatile boolean failing;

        @Override
        public List<OrderSnapshot> orders() {
            if (failing) {
                throw new IllegalStateException("order-service unreachable");
            }
            return orders;
        }

        @Override
        public List<PaymentSnapshot> payments() {
            return payments;
        }
    }

    @TestConfiguration
    static class FakeSnapshotsConfig {
        @Bean
        @Primary
        FakeSnapshots fakeSnapshots() {
            return new FakeSnapshots();
        }
    }
}
