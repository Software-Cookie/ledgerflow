package com.ledgerflow.query;

import com.ledgerflow.events.EventEnvelope;
import com.ledgerflow.events.EventJson;
import com.ledgerflow.events.Topics;
import com.ledgerflow.events.messages.OrderMessages.OrderItem;
import com.ledgerflow.events.messages.OrderMessages.OrderStatusChanged;
import com.ledgerflow.inbox.EventDispatcher;
import com.ledgerflow.query.application.OrderProjection;
import com.ledgerflow.testsupport.Containers;
import com.ledgerflow.testsupport.KafkaTestSupport;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class OrderProjectionIT {

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry registry) {
        Containers.registerDatabase(registry, "query");
        Containers.registerKafka(registry);
    }

    @Autowired EventDispatcher dispatcher;
    @Autowired OrderProjection projection;
    @Autowired MockMvc mvc;

    private final Instant t0 = Instant.parse("2026-10-29T10:00:00Z");

    @Test
    void outOfOrderEventsConvergeToTheNewestState() {
        UUID order = UUID.randomUUID();
        String customer = "c-" + UUID.randomUUID();
        // the network reordered them: CONFIRMED (v4) first, then PENDING (v1), PAID (v3), STOCK_RESERVED (v2)
        dispatcher.dispatch(event(order, customer, 4, "CONFIRMED", "PAID"));
        dispatcher.dispatch(event(order, customer, 1, "PENDING", null));
        dispatcher.dispatch(event(order, customer, 3, "PAID", "STOCK_RESERVED"));
        dispatcher.dispatch(event(order, customer, 2, "STOCK_RESERVED", "PENDING"));

        OrderProjection.OrderView view = projection.order(order).orElseThrow();
        assertThat(view.status()).isEqualTo("CONFIRMED");
        assertThat(view.version()).isEqualTo(4);
        assertThat(view.createdAt()).as("earliest event time wins even if it arrived late").isEqualTo(t0.plusSeconds(1));
        assertThat(projection.history(order)).extracting(OrderProjection.HistoryEntry::status)
                .containsExactly("PENDING", "STOCK_RESERVED", "PAID", "CONFIRMED");
    }

    @Test
    void duplicatesAreHarmless() {
        UUID order = UUID.randomUUID();
        String customer = "d-" + UUID.randomUUID();
        EventEnvelope v1 = event(order, customer, 1, "PENDING", null);
        dispatcher.dispatch(v1);
        dispatcher.dispatch(v1);
        dispatcher.dispatch(event(order, customer, 1, "PENDING", null)); // same version, new event id (relay re-publish)
        assertThat(projection.history(order)).hasSize(1);
        assertThat(projection.ordersOf(customer, 10, 0)).hasSize(1);
        assertThat(projection.summary(customer).orders()).isEqualTo(1);
    }

    @Test
    void customersOnlySeeTheirOwnOrders() throws Exception {
        UUID order = UUID.randomUUID();
        String customer = "e-" + UUID.randomUUID();
        dispatcher.dispatch(event(order, customer, 1, "PENDING", null));
        dispatcher.dispatch(event(order, customer, 4, "CONFIRMED", "PAID"));

        mvc.perform(get("/customers/" + customer + "/orders").header("X-Customer-Id", customer)).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].status").value("CONFIRMED")).andExpect(jsonPath("$[0].itemCount").value(3));
        mvc.perform(get("/customers/" + customer + "/orders").header("X-Customer-Id", "someone-else")).andExpect(status().isForbidden());
        mvc.perform(get("/customers/" + customer + "/orders").header("X-User-Roles", "ADMIN")).andExpect(status().isOk());
        mvc.perform(get("/customers/" + customer + "/summary").header("X-Customer-Id", customer)).andExpect(status().isOk())
                .andExpect(jsonPath("$.confirmed").value(1)).andExpect(jsonPath("$.spentMinor").value(3_000));
        mvc.perform(get("/customers/" + customer + "/summary").header("X-Customer-Id", "x")).andExpect(status().isForbidden());
        mvc.perform(get("/order-views/" + order).header("X-Customer-Id", customer)).andExpect(status().isOk())
                .andExpect(jsonPath("$.history.length()").value(2));
        mvc.perform(get("/order-views/" + order).header("X-Customer-Id", "x")).andExpect(status().isNotFound());
    }

    @Test
    void projectsFromKafka() {
        UUID order = UUID.randomUUID();
        String customer = "k-" + UUID.randomUUID();
        KafkaTestSupport.send(Containers.redpanda().getBootstrapServers(), Topics.ORDER_EVENTS, order.toString(),
                EventJson.write(event(order, customer, 1, "PENDING", null)), Map.of());
        await().atMost(Duration.ofSeconds(30)).until(() -> projection.order(order).isPresent());
    }

    private EventEnvelope event(UUID order, String customer, long version, String status, String previous) {
        OrderStatusChanged payload = new OrderStatusChanged(order, customer, customer + "@example.com", "acme", status, previous,
                3_000, "USD", List.of(new OrderItem("ACME-MUG", 3, 1_000)), null);
        return new EventEnvelope(UUID.randomUUID(), "OrderStatusChanged", 2, "Order", order.toString(), version,
                t0.plusSeconds(version), null, null, EventJson.mapper().valueToTree(payload));
    }
}
