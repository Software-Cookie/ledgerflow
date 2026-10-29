package com.ledgerflow.notification;

import com.fasterxml.jackson.databind.JsonNode;
import com.ledgerflow.events.EventEnvelope;
import com.ledgerflow.events.EventJson;
import com.ledgerflow.events.messages.OrderMessages.OrderItem;
import com.ledgerflow.events.messages.OrderMessages.OrderStatusChanged;
import com.ledgerflow.inbox.EventDispatcher;
import com.ledgerflow.notification.application.NotificationService;
import com.ledgerflow.testsupport.Containers;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = "ledgerflow.notifications.send-interval=PT0.3S")
@AutoConfigureMockMvc
class NotificationIT {

    static final GenericContainer<?> MAILPIT = new GenericContainer<>("axllent/mailpit:v1.32")
            .withExposedPorts(1025, 8025).waitingFor(Wait.forHttp("/livez").forPort(8025));

    static {
        MAILPIT.start();
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry registry) {
        Containers.registerDatabase(registry, "notifications");
        Containers.registerKafka(registry);
        registry.add("spring.mail.host", MAILPIT::getHost);
        registry.add("spring.mail.port", () -> MAILPIT.getMappedPort(1025));
    }

    @Autowired EventDispatcher dispatcher;
    @Autowired NotificationService notifications;
    @Autowired JdbcTemplate jdbc;
    @Autowired MockMvc mvc;

    private final HttpClient http = HttpClient.newHttpClient();

    @Test
    void confirmedOrderSendsExactlyOneEmailEvenIfTheEventIsDuplicated() throws Exception {
        UUID order = UUID.randomUUID();
        String email = "alice+" + order.toString().substring(0, 6) + "@example.com";
        EventEnvelope event = event(order, "alice", email, "CONFIRMED", null);
        dispatcher.dispatch(event);
        dispatcher.dispatch(event);

        List<JsonNode> mails = await().atMost(Duration.ofSeconds(20)).until(() -> mailsTo(email), l -> !l.isEmpty());
        Thread.sleep(1_000);
        assertThat(mailsTo(email)).hasSize(1);
        assertThat(mails.get(0).path("Subject").asText()).contains("confirmed").contains("USD 30.00");
        assertThat(mails.get(0).path("MessageID").asText()).isEqualTo(event.eventId() + "@ledgerflow.local");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM notification WHERE order_id = ?", Integer.class, order)).isEqualTo(1);
    }

    @Test
    void v1EventWithoutEmailFallsBackAndNonFinalStatusesAreSilent() {
        UUID order = UUID.randomUUID();
        dispatcher.dispatch(event(order, "bob-" + order.toString().substring(0, 4), null, "PENDING", null));
        dispatcher.dispatch(event(order, "bob-" + order.toString().substring(0, 4), null, "CANCELLED", "PAYMENT failed: card_declined"));
        await().atMost(Duration.ofSeconds(20)).until(() -> "SENT".equals(jdbc.queryForObject(
                "SELECT status FROM notification WHERE order_id = ?", String.class, order)));
        assertThat(jdbc.queryForObject("SELECT recipient FROM notification WHERE order_id = ?", String.class, order))
                .endsWith("@customers.ledgerflow.local");
        assertThat(jdbc.queryForObject("SELECT body FROM notification WHERE order_id = ?", String.class, order)).contains("card_declined");
    }

    @Test
    void smtpOutageDelaysButNeverLosesEmail() throws Exception {
        String id = MAILPIT.getContainerId();
        MAILPIT.getDockerClient().pauseContainerCmd(id).exec();
        UUID order = UUID.randomUUID();
        String email = "carol+" + order.toString().substring(0, 6) + "@example.com";
        try {
            dispatcher.dispatch(event(order, "carol", email, "REFUNDED", null));
            await().atMost(Duration.ofSeconds(30)).until(() -> {
                Integer attempts = jdbc.queryForObject("SELECT attempts FROM notification WHERE order_id = ?", Integer.class, order);
                return attempts != null && attempts >= 1 && "PENDING".equals(
                        jdbc.queryForObject("SELECT status FROM notification WHERE order_id = ?", String.class, order));
            });
        } finally {
            MAILPIT.getDockerClient().unpauseContainerCmd(id).exec();
        }
        await().atMost(Duration.ofSeconds(30)).until(() -> mailsTo(email), l -> l.size() == 1);
        assertThat(jdbc.queryForObject("SELECT status FROM notification WHERE order_id = ?", String.class, order)).isEqualTo("SENT");
        mvc.perform(get("/notifications")).andExpect(status().isOk()).andExpect(jsonPath("$.counts.SENT").isNumber());
        mvc.perform(get("/notifications").param("customerId", "carol")).andExpect(status().isOk());
    }

    private List<JsonNode> mailsTo(String address) throws Exception {
        HttpResponse<String> r = http.send(HttpRequest.newBuilder(URI.create("http://" + MAILPIT.getHost() + ":"
                + MAILPIT.getMappedPort(8025) + "/api/v1/messages?limit=500")).build(), HttpResponse.BodyHandlers.ofString());
        List<JsonNode> result = new ArrayList<>();
        for (JsonNode m : EventJson.mapper().readTree(r.body()).path("messages")) {
            for (JsonNode to : m.path("To")) {
                if (address.equals(to.path("Address").asText())) {
                    result.add(m);
                }
            }
        }
        return result;
    }

    private static EventEnvelope event(UUID order, String customer, String email, String status, String reason) {
        OrderStatusChanged payload = new OrderStatusChanged(order, customer, email, "acme", status, null, 3_000, "USD",
                List.of(new OrderItem("ACME-MUG", 1, 3_000)), reason);
        return new EventEnvelope(UUID.randomUUID(), "OrderStatusChanged", email == null ? 1 : 2, "Order", order.toString(), 4,
                Instant.now(), null, null, EventJson.mapper().valueToTree(payload));
    }
}
