package com.ledgerflow.payment.application;

import com.fasterxml.jackson.databind.JsonNode;
import com.ledgerflow.payment.provider.MockPaymentProvider;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

/**
 * Applies verified provider webhooks. Duplicates (same event id, delivered again) are recorded once and then
 * acknowledged with 200 without doing anything - the provider must stop retrying, but nothing may happen twice.
 */
@Service
public class WebhookService {

    public enum Outcome { APPLIED, DUPLICATE, NO_CHANGE, UNKNOWN_CHARGE }

    private static final Logger log = LoggerFactory.getLogger(WebhookService.class);

    private final JdbcTemplate jdbc;
    private final PaymentService payments;
    private final MeterRegistry meters;

    public WebhookService(JdbcTemplate jdbc, PaymentService payments, MeterRegistry meters) {
        this.jdbc = jdbc;
        this.payments = payments;
        this.meters = meters;
    }

    @Transactional
    public Outcome handle(JsonNode event, String rawBody) {
        String id = event.path("id").asText();
        String type = event.path("type").asText();
        int inserted = jdbc.update("INSERT INTO webhook_event (id, type, payload) VALUES (?, ?, ?) ON CONFLICT (id) DO NOTHING",
                id, type, rawBody);
        if (inserted == 0) {
            meters.counter("ledgerflow.payment.webhooks", "outcome", "duplicate").increment();
            return Outcome.DUPLICATE;
        }
        JsonNode data = event.path("data");
        UUID orderId;
        try {
            orderId = UUID.fromString(data.path("orderRef").asText());
        } catch (IllegalArgumentException e) {
            log.warn("Webhook {} references unknown order '{}'", id, data.path("orderRef").asText());
            return Outcome.UNKNOWN_CHARGE;
        }
        String status = switch (type) {
            case "charge.succeeded" -> "SUCCEEDED";
            case "charge.failed" -> "FAILED";
            default -> null;
        };
        if (status == null) {
            return Outcome.NO_CHANGE; // event types we do not care about are acknowledged and ignored
        }
        MockPaymentProvider.Charge charge = new MockPaymentProvider.Charge(data.path("chargeId").asText(),
                data.path("idempotencyKey").asText(), orderId.toString(), status,
                data.path("failureReason").isNull() ? null : data.path("failureReason").asText(),
                data.path("amountMinor").asLong(), data.path("currency").asText(), 0, null);
        boolean changed = payments.settle(orderId, charge, id);
        meters.counter("ledgerflow.payment.webhooks", "outcome", changed ? "applied" : "no_change").increment();
        return changed ? Outcome.APPLIED : Outcome.NO_CHANGE;
    }
}
