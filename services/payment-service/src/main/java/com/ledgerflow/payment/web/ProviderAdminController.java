package com.ledgerflow.payment.web;

import com.ledgerflow.payment.provider.MockPaymentProvider;
import com.ledgerflow.payment.provider.ProviderSettings;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Chaos controls for demos and load tests: make the provider decline, time out, go async, duplicate webhooks. */
@RestController
@RequestMapping("/payments/admin/provider")
public class ProviderAdminController {

    private final MockPaymentProvider provider;

    public ProviderAdminController(MockPaymentProvider provider) {
        this.provider = provider;
    }

    @GetMapping
    public ProviderSettings get() {
        return provider.settings();
    }

    @PutMapping
    public ProviderSettings put(@Valid @RequestBody ProviderSettings settings) {
        provider.update(settings);
        return provider.settings();
    }
}
