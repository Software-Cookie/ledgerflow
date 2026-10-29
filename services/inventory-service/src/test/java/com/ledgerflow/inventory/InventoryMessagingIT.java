package com.ledgerflow.inventory;

import com.ledgerflow.events.EventEnvelope;
import com.ledgerflow.events.EventJson;
import com.ledgerflow.events.Topics;
import com.ledgerflow.events.messages.InventoryMessages.ReleaseStock;
import com.ledgerflow.events.messages.InventoryMessages.StockLine;
import com.ledgerflow.events.messages.InventoryMessages.StockReleased;
import com.ledgerflow.inventory.domain.Product;
import com.ledgerflow.testsupport.Containers;
import com.ledgerflow.testsupport.KafkaTestSupport;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class InventoryMessagingIT extends InventoryTestBase {

    @Autowired MockMvc mvc;

    @Test
    void reserveThenReleaseOverKafka() throws Exception {
        Product p = product(5, 1_000);
        UUID order = UUID.randomUUID();
        String bootstrap = Containers.redpanda().getBootstrapServers();
        try (KafkaConsumer<String, String> replies = KafkaTestSupport.consumer(bootstrap, List.of(Topics.INVENTORY_EVENTS))) {
            KafkaTestSupport.send(bootstrap, Topics.INVENTORY_COMMANDS, order.toString(),
                    EventJson.write(envelope("ReserveStock", order, reserve(order, new StockLine(p.getSku(), 2, 1_000)))), Map.of());
            List<ConsumerRecord<String, String>> got = KafkaTestSupport.await(replies, r -> r.key().equals(order.toString()), 1, Duration.ofSeconds(30));
            assertThat(EventJson.readEnvelope(got.get(0).value()).eventType()).isEqualTo("StockReserved");

            mvc.perform(get("/inventory/reservations/" + order)).andExpect(status().isOk())
                    .andExpect(jsonPath("$.status").value("RESERVED"));
            mvc.perform(get("/inventory/products/" + p.getSku())).andExpect(status().isOk())
                    .andExpect(jsonPath("$.available").value(3)).andExpect(jsonPath("$.price").value("USD 10.00"));

            KafkaTestSupport.send(bootstrap, Topics.INVENTORY_COMMANDS, order.toString(),
                    EventJson.write(envelope("ReleaseStock", order, new ReleaseStock(UUID.randomUUID(), order, "payment failed"))), Map.of());
            got = KafkaTestSupport.await(replies, r -> r.key().equals(order.toString()), 1, Duration.ofSeconds(30));
            EventEnvelope released = EventJson.readEnvelope(got.get(0).value());
            assertThat(released.eventType()).isEqualTo("StockReleased");
            assertThat(released.payloadAs(StockReleased.class).released()).isTrue();
        }
        mvc.perform(get("/inventory/products")).andExpect(status().isOk());
        mvc.perform(post("/inventory/products/" + p.getSku() + "/restock").contentType(MediaType.APPLICATION_JSON).content("{\"quantity\":10}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.available").value(15));
        mvc.perform(post("/inventory/products/" + p.getSku() + "/restock").contentType(MediaType.APPLICATION_JSON).content("{\"quantity\":0}"))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/inventory/products/NOPE")).andExpect(status().isNotFound());
        mvc.perform(get("/inventory/reservations/" + UUID.randomUUID())).andExpect(status().isNotFound());
    }
}
