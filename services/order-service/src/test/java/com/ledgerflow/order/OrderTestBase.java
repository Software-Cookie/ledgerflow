package com.ledgerflow.order;

import com.fasterxml.jackson.databind.JsonNode;
import com.ledgerflow.events.EventEnvelope;
import com.ledgerflow.events.EventJson;
import com.ledgerflow.inbox.EventDispatcher;
import com.ledgerflow.order.application.OrderService;
import com.ledgerflow.order.domain.Order;
import com.ledgerflow.testsupport.Containers;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Saga tests drive the orchestrator through the real inbox path ({@link EventDispatcher}) and read the commands it
 * wrote to the outbox. The relay and Kafka consumers are off, and the timeout scanner is paused, so every step is
 * deterministic: the test decides when a reply arrives and when a deadline passes.
 */
@SpringBootTest(properties = {
        "ledgerflow.outbox.relay.enabled=false",
        "ledgerflow.consumer.listeners-enabled=false",
        "ledgerflow.saga.timeout-scan-interval=PT1H",
        "ledgerflow.saga.max-attempts=2"
})
@AutoConfigureMockMvc
public abstract class OrderTestBase {

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry registry) {
        Containers.registerDatabase(registry, "orders");
        Containers.registerKafka(registry);
    }

    @Autowired protected OrderService orders;
    @Autowired protected EventDispatcher dispatcher;
    @Autowired protected JdbcTemplate jdbc;

    protected Order place() {
        return orders.place(new OrderService.PlaceOrder("alice", "alice@example.com", "acme", "USD",
                List.of(new Order.Item("ACME-MUG", 2, 1_200)), null)).order();
    }

    /** Commands the saga sent for this order, in order, as event types. */
    protected List<String> commands(UUID order) {
        return jdbc.queryForList("""
                SELECT event_type FROM outbox_event WHERE aggregate_id = ? AND topic LIKE '%.commands' ORDER BY id""",
                String.class, order.toString());
    }

    protected JsonNode lastCommand(UUID order) {
        String envelope = jdbc.queryForObject("""
                SELECT envelope FROM outbox_event WHERE aggregate_id = ? AND topic LIKE '%.commands' ORDER BY id DESC LIMIT 1""",
                String.class, order.toString());
        return EventJson.readEnvelope(envelope).payload();
    }

    protected String sagaId(UUID order, String type) {
        return jdbc.queryForObject("SELECT id::text FROM saga_instance WHERE aggregate_id = ? AND saga_type = ?",
                String.class, order.toString(), type);
    }

    protected String sagaState(UUID order, String type) {
        return jdbc.queryForObject("SELECT state FROM saga_instance WHERE aggregate_id = ? AND saga_type = ?",
                String.class, order.toString(), type);
    }

    protected String orderStatus(UUID order) {
        return jdbc.queryForObject("SELECT status FROM orders WHERE id = ?", String.class, order);
    }

    /** Delivers a participant reply through the inbox, exactly as the Kafka listener would. */
    protected EventEnvelope reply(UUID order, String sagaType, String eventType, Object payload) {
        EventEnvelope env = new EventEnvelope(UUID.randomUUID(), eventType, 1, "X", order.toString(), 0, Instant.now(),
                sagaId(order, sagaType), null, EventJson.mapper().valueToTree(payload));
        dispatcher.dispatch(env);
        return env;
    }

    /** Pretends the step's deadline already passed. */
    protected void expireDeadline(UUID order, String sagaType) {
        jdbc.update("UPDATE saga_instance SET deadline_at = now() - interval '1 second' WHERE aggregate_id = ? AND saga_type = ?",
                order.toString(), sagaType);
    }
}
