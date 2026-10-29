package com.ledgerflow.gateway;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ledgerflow.testsupport.Containers;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.reactive.server.WebTestClient;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "ledgerflow.gateway.rate-limit.replenish-rate=2",
        "ledgerflow.gateway.rate-limit.burst-capacity=4"
})
class GatewayIT {

    /** Stand-in for every backend service: echoes the path and identity headers it received. */
    static final HttpServer BACKEND = startBackend();
    static final ObjectMapper JSON = new ObjectMapper();

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry registry) {
        Containers.registerRedis(registry);
        String url = "http://localhost:" + BACKEND.getAddress().getPort();
        for (String s : new String[]{"order", "inventory", "payment", "ledger", "notification", "query"}) {
            registry.add("ledgerflow.gateway.services." + s, () -> url);
        }
    }

    @AfterAll
    static void stop() {
        BACKEND.stop(0);
    }

    @Autowired WebTestClient web;

    @Test
    void loginIssuesATokenAndRejectsBadCredentials() {
        String token = login("alice", "password");
        assertThat(token.split("\\.")).hasSize(3);
        web.post().uri("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("username", "alice", "password", "nope")).exchange().expectStatus().isUnauthorized();
        web.post().uri("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("username", "ghost", "password", "password")).exchange().expectStatus().isUnauthorized();
        web.get().uri("/api/auth/me").headers(h -> h.setBearerAuth(token)).exchange().expectStatus().isOk()
                .expectBody().jsonPath("$.customerId").isEqualTo("alice");
    }

    @Test
    void protectedRoutesNeedAValidToken() {
        web.get().uri("/api/orders").exchange().expectStatus().isUnauthorized();
        web.get().uri("/api/orders").headers(h -> h.setBearerAuth("not.a.jwt")).exchange().expectStatus().isUnauthorized();
        // a token signed with another key is rejected
        String forged = login("alice", "password");
        String tampered = forged.substring(0, forged.lastIndexOf('.') + 1) + "AAAA" + forged.substring(forged.lastIndexOf('.') + 5);
        web.get().uri("/api/orders").headers(h -> h.setBearerAuth(tampered)).exchange().expectStatus().isUnauthorized();
    }

    @Test
    void routesWithPrefixStrippedAndIdentityFromTheTokenOnly() throws Exception {
        String token = login("alice", "password");
        byte[] body = web.get().uri("/api/orders/123")
                .headers(h -> {
                    h.setBearerAuth(token);
                    h.set("X-Customer-Id", "admin");      // spoofing attempt
                    h.set("X-User-Roles", "ADMIN");        // spoofing attempt
                })
                .exchange().expectStatus().isOk().expectBody().returnResult().getResponseBody();
        JsonNode echo = JSON.readTree(body);
        assertThat(echo.get("path").asText()).isEqualTo("/orders/123");
        assertThat(echo.get("customerId").asText()).isEqualTo("alice");
        assertThat(echo.get("roles").asText()).isEqualTo("CUSTOMER");
        assertThat(echo.get("email").asText()).isEqualTo("alice@example.com");
    }

    @Test
    void adminAreasNeedTheAdminRole() {
        String customer = login("alice", "password");
        String admin = login("admin", "admin");
        web.get().uri("/api/ledger/accounts").headers(h -> h.setBearerAuth(customer)).exchange().expectStatus().isForbidden();
        web.get().uri("/api/ledger/accounts").headers(h -> h.setBearerAuth(admin)).exchange().expectStatus().isOk();
        web.get().uri("/api/admin/payment/dlq").headers(h -> h.setBearerAuth(customer)).exchange().expectStatus().isForbidden();
        web.get().uri("/api/admin/payment/dlq").headers(h -> h.setBearerAuth(admin)).exchange().expectStatus().isOk()
                .expectBody().jsonPath("$.path").isEqualTo("/admin/dlq");
        web.put().uri("/api/payments/admin/provider").headers(h -> h.setBearerAuth(customer)).exchange().expectStatus().isForbidden();
    }

    @Test
    void publicRoutesNeedNoTokenAndCannotCarryIdentity() throws Exception {
        byte[] body = web.get().uri("/api/inventory/products").header("X-Customer-Id", "evil").exchange()
                .expectStatus().isOk().expectBody().returnResult().getResponseBody();
        assertThat(JSON.readTree(body).get("customerId").isNull()).isTrue();
        web.post().uri("/api/webhooks/provider").bodyValue("{}").exchange().expectStatus().isOk()
                .expectBody().jsonPath("$.path").isEqualTo("/webhooks/provider");
        web.get().uri("/actuator/health").exchange().expectStatus().isOk();
    }

    @Test
    void tokenBucketRateLimitReturns429() {
        String token = login("bob", "password");
        int limited = 0;
        for (int i = 0; i < 12; i++) {
            HttpStatus status = (HttpStatus) web.get().uri("/api/customers/bob/orders").headers(h -> h.setBearerAuth(token))
                    .exchange().returnResult(String.class).getStatus();
            if (status == HttpStatus.TOO_MANY_REQUESTS) {
                limited++;
            }
        }
        assertThat(limited).as("burst 4, refill 2/s: most of 12 instant calls are limited").isGreaterThanOrEqualTo(6);
    }

    private String login(String user, String password) {
        byte[] body = web.post().uri("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("username", user, "password", password))
                .exchange().expectStatus().isOk().expectBody().returnResult().getResponseBody();
        try {
            return JSON.readTree(body).get("accessToken").asText();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static HttpServer startBackend() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
            server.createContext("/", exchange -> {
                Map<String, Object> echo = new LinkedHashMap<>();
                echo.put("method", exchange.getRequestMethod());
                echo.put("path", exchange.getRequestURI().getPath());
                echo.put("customerId", exchange.getRequestHeaders().getFirst("X-Customer-Id"));
                echo.put("email", exchange.getRequestHeaders().getFirst("X-Customer-Email"));
                echo.put("roles", exchange.getRequestHeaders().getFirst("X-User-Roles"));
                byte[] out = JSON.writeValueAsBytes(echo);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, out.length);
                exchange.getResponseBody().write(out);
                exchange.close();
            });
            server.start();
            return server;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static String utf8(byte[] b) {
        return new String(b, StandardCharsets.UTF_8);
    }
}
