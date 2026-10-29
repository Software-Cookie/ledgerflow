package com.ledgerflow.gateway.routing;

import com.ledgerflow.gateway.config.GatewayProperties;
import org.springframework.cloud.gateway.filter.ratelimit.KeyResolver;
import org.springframework.cloud.gateway.filter.ratelimit.RedisRateLimiter;
import org.springframework.cloud.gateway.route.RouteLocator;
import org.springframework.cloud.gateway.route.builder.GatewayFilterSpec;
import org.springframework.cloud.gateway.route.builder.RouteLocatorBuilder;
import org.springframework.cloud.gateway.route.builder.UriSpec;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import reactor.core.publisher.Mono;

import java.net.InetSocketAddress;
import java.util.Optional;

/**
 * Public API surface: {@code /api/<area>/**} is routed to the owning service with the {@code /api} prefix removed.
 * {@code /internal/**} and {@code /actuator/**} of the services are never routed.
 */
@Configuration
public class RoutesConfig {

    @Bean
    public RouteLocator routes(RouteLocatorBuilder builder, GatewayProperties props, RedisRateLimiter limiter, KeyResolver keys) {
        return builder.routes()
                .route("orders", r -> r.path("/api/orders", "/api/orders/**").filters(f -> api(f, limiter, keys)).uri(props.serviceUrl("order")))
                .route("inventory", r -> r.path("/api/inventory/**").filters(f -> api(f, limiter, keys)).uri(props.serviceUrl("inventory")))
                .route("payments", r -> r.path("/api/payments", "/api/payments/**").filters(f -> api(f, limiter, keys)).uri(props.serviceUrl("payment")))
                .route("webhooks", r -> r.path("/api/webhooks/**").filters(f -> api(f, limiter, keys)).uri(props.serviceUrl("payment")))
                .route("ledger", r -> r.path("/api/ledger/**").filters(f -> api(f, limiter, keys)).uri(props.serviceUrl("ledger")))
                .route("query", r -> r.path("/api/customers/**", "/api/order-views/**").filters(f -> api(f, limiter, keys)).uri(props.serviceUrl("query")))
                .route("notifications", r -> r.path("/api/notifications", "/api/notifications/**").filters(f -> api(f, limiter, keys)).uri(props.serviceUrl("notification")))
                .route("dlq-order", r -> dlq(r.path("/api/admin/order/dlq/**"), "order", limiter, keys).uri(props.serviceUrl("order")))
                .route("dlq-inventory", r -> dlq(r.path("/api/admin/inventory/dlq/**"), "inventory", limiter, keys).uri(props.serviceUrl("inventory")))
                .route("dlq-payment", r -> dlq(r.path("/api/admin/payment/dlq/**"), "payment", limiter, keys).uri(props.serviceUrl("payment")))
                .route("dlq-ledger", r -> dlq(r.path("/api/admin/ledger/dlq/**"), "ledger", limiter, keys).uri(props.serviceUrl("ledger")))
                .route("dlq-query", r -> dlq(r.path("/api/admin/query/dlq/**"), "query", limiter, keys).uri(props.serviceUrl("query")))
                .route("dlq-notification", r -> dlq(r.path("/api/admin/notification/dlq/**"), "notification", limiter, keys).uri(props.serviceUrl("notification")))
                .build();
    }

    private static GatewayFilterSpec api(GatewayFilterSpec f, RedisRateLimiter limiter, KeyResolver keys) {
        return f.rewritePath("/api/(?<rest>.*)", "/${rest}")
                .requestRateLimiter(c -> c.setRateLimiter(limiter).setKeyResolver(keys));
    }

    private static UriSpec dlq(org.springframework.cloud.gateway.route.builder.BooleanSpec spec, String service,
                               RedisRateLimiter limiter, KeyResolver keys) {
        return spec.filters(f -> f.rewritePath("/api/admin/" + service + "/(?<rest>.*)", "/admin/${rest}")
                .requestRateLimiter(c -> c.setRateLimiter(limiter).setKeyResolver(keys)));
    }

    /** Token bucket in Redis (atomic Lua script): shared by all gateway replicas, so the limit is global. */
    @Bean
    public RedisRateLimiter redisRateLimiter(GatewayProperties props) {
        return new RedisRateLimiter(props.rateLimit().replenishRate(), props.rateLimit().burstCapacity(), 1);
    }

    /** Limit per authenticated user; anonymous calls (login, webhooks, catalog) are limited per client IP. */
    @Bean
    @Primary
    public KeyResolver userOrIpKeyResolver() {
        return exchange -> exchange.getPrincipal()
                .map(p -> "user:" + p.getName())
                .switchIfEmpty(Mono.fromSupplier(() -> "ip:" + Optional.ofNullable(exchange.getRequest().getRemoteAddress())
                        .map(InetSocketAddress::getHostString).orElse("unknown")));
    }
}
