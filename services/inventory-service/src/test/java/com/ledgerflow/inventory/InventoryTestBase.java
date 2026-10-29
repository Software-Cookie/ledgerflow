package com.ledgerflow.inventory;

import com.ledgerflow.events.EventEnvelope;
import com.ledgerflow.events.EventJson;
import com.ledgerflow.events.messages.InventoryMessages.ReserveStock;
import com.ledgerflow.events.messages.InventoryMessages.StockLine;
import com.ledgerflow.inventory.domain.Product;
import com.ledgerflow.inventory.domain.ProductRepository;
import com.ledgerflow.testsupport.Containers;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** One shared context for all inventory integration tests (see LedgerTestBase for why). */
@SpringBootTest
@AutoConfigureMockMvc
public abstract class InventoryTestBase {

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry registry) {
        Containers.registerDatabase(registry, "inventory");
        Containers.registerKafka(registry);
    }

    @Autowired protected ProductRepository products;

    protected Product product(int available, long price) {
        String sku = "T-" + UUID.randomUUID().toString().substring(0, 8);
        return products.saveAndFlush(new Product(sku, "Test " + sku, "test-merchant", price, "USD", available));
    }

    protected static ReserveStock reserve(UUID order, StockLine... lines) {
        return new ReserveStock(UUID.randomUUID(), order, "USD", List.of(lines));
    }

    protected static EventEnvelope envelope(String type, UUID order, Object payload) {
        return new EventEnvelope(UUID.randomUUID(), type, 1, "Order", order.toString(), 0, Instant.now(),
                UUID.randomUUID().toString(), null, EventJson.mapper().valueToTree(payload));
    }
}
