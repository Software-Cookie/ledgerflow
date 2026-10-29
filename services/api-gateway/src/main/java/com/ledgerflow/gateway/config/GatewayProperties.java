package com.ledgerflow.gateway.config;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

import java.time.Duration;
import java.util.List;
import java.util.Map;

@Validated
@ConfigurationProperties("ledgerflow.gateway")
public record GatewayProperties(
        @NotBlank @Size(min = 32, message = "HS256 needs a secret of at least 32 bytes") String jwtSecret,
        Duration tokenTtl,
        @Valid List<User> users,
        Map<String, String> services,
        RateLimit rateLimit,
        List<String> corsOrigins) {

    public GatewayProperties {
        tokenTtl = tokenTtl == null ? Duration.ofHours(2) : tokenTtl;
        users = users == null ? List.of() : List.copyOf(users);
        services = services == null ? Map.of() : Map.copyOf(services);
        rateLimit = rateLimit == null ? new RateLimit(50, 100) : rateLimit;
        corsOrigins = corsOrigins == null ? List.of() : List.copyOf(corsOrigins);
    }

    /**
     * Demo identity store. Passwords are stored as DelegatingPasswordEncoder hashes ({@code {bcrypt}$2a$...}).
     * In a real deployment this is an IdP (Keycloak, Auth0, Google Identity) issuing the JWTs instead.
     */
    public record User(@NotBlank String username, @NotBlank String passwordHash, @NotBlank String customerId,
                       String email, List<String> roles) {
        public User {
            roles = roles == null ? List.of("CUSTOMER") : List.copyOf(roles);
        }
    }

    /** Token bucket per user (or per IP when anonymous): refills {@code replenishRate}/s up to {@code burstCapacity}. */
    public record RateLimit(int replenishRate, int burstCapacity) {
    }

    public String serviceUrl(String name) {
        String url = services.get(name);
        if (url == null) {
            throw new IllegalStateException("ledgerflow.gateway.services." + name + " is not configured");
        }
        return url;
    }
}
