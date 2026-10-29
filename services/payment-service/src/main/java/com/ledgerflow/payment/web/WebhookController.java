package com.ledgerflow.payment.web;

import com.fasterxml.jackson.databind.JsonNode;
import com.ledgerflow.events.EventJson;
import com.ledgerflow.payment.application.WebhookService;
import com.ledgerflow.payment.domain.WebhookSignature;
import com.ledgerflow.payment.provider.ProviderProperties;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

import java.time.Clock;
import java.time.Duration;
import java.util.Map;

/**
 * Receives provider webhooks. Order of checks matters: verify the signature on the RAW body first (re-serialised
 * JSON would not match), then the timestamp (replay window), then dedupe by event id.
 */
@RestController
public class WebhookController {

    private final WebhookService webhooks;
    private final ProviderProperties provider;
    private final Duration tolerance;
    private final Clock clock;
    private final MeterRegistry meters;

    public WebhookController(WebhookService webhooks, ProviderProperties provider, Clock clock, MeterRegistry meters,
                             @Value("${ledgerflow.payment.webhook-tolerance:PT5M}") Duration tolerance) {
        this.webhooks = webhooks;
        this.provider = provider;
        this.clock = clock;
        this.meters = meters;
        this.tolerance = tolerance;
    }

    @PostMapping("/webhooks/provider")
    public ResponseEntity<?> receive(@RequestHeader(value = WebhookSignature.HEADER, required = false) String signature,
                                     @RequestBody String body) {
        WebhookSignature.Result check = WebhookSignature.verify(provider.webhookSecret(), signature, body, clock.instant(), tolerance);
        if (check != WebhookSignature.Result.VALID) {
            meters.counter("ledgerflow.payment.webhooks", "outcome", check.name().toLowerCase()).increment();
            HttpStatus status = check == WebhookSignature.Result.BAD_SIGNATURE ? HttpStatus.UNAUTHORIZED : HttpStatus.BAD_REQUEST;
            return ResponseEntity.status(status).body(ProblemDetail.forStatusAndDetail(status, "Webhook rejected: " + check));
        }
        JsonNode event;
        try {
            event = EventJson.mapper().readTree(body);
        } catch (Exception e) {
            return ResponseEntity.badRequest().body(ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, "Body is not JSON"));
        }
        WebhookService.Outcome outcome = webhooks.handle(event, body);
        return ResponseEntity.ok(Map.of("received", true, "outcome", outcome.name()));
    }
}
