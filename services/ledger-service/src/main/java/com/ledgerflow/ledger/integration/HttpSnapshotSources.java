package com.ledgerflow.ledger.integration;

import com.ledgerflow.events.internal.ReconciliationSnapshots.OrderSnapshot;
import com.ledgerflow.events.internal.ReconciliationSnapshots.PaymentSnapshot;
import com.ledgerflow.ledger.application.LedgerProperties;
import com.ledgerflow.ledger.application.SnapshotSources;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.time.Duration;
import java.util.List;

/**
 * Pulls snapshots over internal HTTP. Fine for a demo-sized dataset; at scale the same checks would run in a
 * warehouse fed by CDC (see docs/adr/ADR-007).
 */
@Component
public class HttpSnapshotSources implements SnapshotSources.Orders, SnapshotSources.Payments {

    private final RestClient orders;
    private final RestClient payments;

    public HttpSnapshotSources(RestClient.Builder builder, LedgerProperties properties) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(3));
        factory.setReadTimeout(Duration.ofSeconds(30));
        this.orders = builder.clone().requestFactory(factory).baseUrl(properties.reconciliation().orderServiceUrl()).build();
        this.payments = builder.clone().requestFactory(factory).baseUrl(properties.reconciliation().paymentServiceUrl()).build();
    }

    @Override
    public List<OrderSnapshot> orders() {
        return orders.get().uri("/internal/reconciliation/orders").retrieve()
                .body(new ParameterizedTypeReference<List<OrderSnapshot>>() {
                });
    }

    @Override
    public List<PaymentSnapshot> payments() {
        return payments.get().uri("/internal/reconciliation/payments").retrieve()
                .body(new ParameterizedTypeReference<List<PaymentSnapshot>>() {
                });
    }
}
