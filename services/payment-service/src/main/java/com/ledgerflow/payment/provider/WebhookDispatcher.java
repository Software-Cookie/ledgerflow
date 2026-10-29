package com.ledgerflow.payment.provider;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.ledgerflow.events.EventJson;
import com.ledgerflow.payment.domain.WebhookSignature;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.util.List;

/**
 * The provider's side of webhooks: once a charge is settled it POSTs a signed {@code charge.succeeded} /
 * {@code charge.failed} event to our endpoint, {@code 1 + duplicateWebhooks} times with the SAME event id, and
 * keeps retrying until it gets a 2xx (at-least-once delivery, like every real PSP).
 */
@Component
public class WebhookDispatcher {

    private static final Logger log = LoggerFactory.getLogger(WebhookDispatcher.class);

    private final JdbcTemplate jdbc;
    private final MockPaymentProvider provider;
    private final ProviderProperties properties;
    private final Clock clock;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();

    public WebhookDispatcher(JdbcTemplate jdbc, MockPaymentProvider provider, ProviderProperties properties, Clock clock) {
        this.jdbc = jdbc;
        this.provider = provider;
        this.properties = properties;
        this.clock = clock;
    }

    @Scheduled(fixedDelayString = "${ledgerflow.provider.webhook-poll:PT0.5S}")
    public void dispatch() {
        try {
            provider.settleDue();
            List<MockPaymentProvider.Charge> due = jdbc.query("""
                    SELECT * FROM provider_charge
                    WHERE webhooks_sent < webhooks_to_send AND status <> 'PENDING' AND settle_at <= ?
                    ORDER BY settle_at LIMIT 50""", MockPaymentProvider.CHARGE, Timestamp.from(clock.instant()));
            for (MockPaymentProvider.Charge charge : due) {
                if (deliver(charge)) {
                    jdbc.update("UPDATE provider_charge SET webhooks_sent = webhooks_sent + 1 WHERE id = ?", charge.id());
                }
            }
        } catch (RuntimeException e) {
            log.warn("Webhook dispatch round failed: {}", e.getMessage());
        }
    }

    boolean deliver(MockPaymentProvider.Charge charge) {
        ObjectNode event = EventJson.mapper().createObjectNode();
        event.put("id", "evt_" + charge.id());
        event.put("type", "SUCCEEDED".equals(charge.status()) ? "charge.succeeded" : "charge.failed");
        event.put("created", clock.instant().getEpochSecond());
        ObjectNode data = event.putObject("data");
        data.put("chargeId", charge.id());
        data.put("idempotencyKey", charge.idempotencyKey());
        data.put("orderRef", charge.orderRef());
        data.put("amountMinor", charge.amountMinor());
        data.put("currency", charge.currency());
        data.put("failureReason", charge.failureReason());
        String body = event.toString();
        String signature = WebhookSignature.sign(properties.webhookSecret(), clock.instant().getEpochSecond(), body);
        try {
            HttpResponse<Void> response = http.send(HttpRequest.newBuilder(URI.create(properties.webhookUrl()))
                    .timeout(Duration.ofSeconds(5))
                    .header("Content-Type", "application/json")
                    .header(WebhookSignature.HEADER, signature)
                    .POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.discarding());
            boolean ok = response.statusCode() / 100 == 2;
            if (!ok) {
                log.warn("Webhook {} rejected with {}", event.get("id").asText(), response.statusCode());
            }
            return ok;
        } catch (java.io.IOException e) {
            log.debug("Webhook endpoint unreachable, will retry: {}", e.getMessage());
            return false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }
}
