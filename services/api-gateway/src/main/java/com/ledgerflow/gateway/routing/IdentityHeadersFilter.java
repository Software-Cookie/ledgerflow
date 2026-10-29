package com.ledgerflow.gateway.routing;

import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.security.Principal;
import java.util.List;

/**
 * Converts the validated JWT into identity headers for the services, and - critically - removes any identity
 * headers the client sent. Without the removal, anyone could send {@code X-User-Roles: ADMIN}.
 */
@Component
public class IdentityHeadersFilter implements GlobalFilter, Ordered {

    public static final String CUSTOMER_ID = "X-Customer-Id";
    public static final String CUSTOMER_EMAIL = "X-Customer-Email";
    public static final String ROLES = "X-User-Roles";

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        return exchange.getPrincipal()
                .map(principal -> withIdentity(exchange, principal))
                .defaultIfEmpty(stripped(exchange))
                .flatMap(chain::filter);
    }

    private static ServerWebExchange stripped(ServerWebExchange exchange) {
        return exchange.mutate().request(r -> r.headers(h -> {
            h.remove(CUSTOMER_ID);
            h.remove(CUSTOMER_EMAIL);
            h.remove(ROLES);
        })).build();
    }

    private static ServerWebExchange withIdentity(ServerWebExchange exchange, Principal principal) {
        ServerWebExchange clean = stripped(exchange);
        if (!(principal instanceof JwtAuthenticationToken token)) {
            return clean;
        }
        Jwt jwt = token.getToken();
        List<String> roles = jwt.getClaimAsStringList("roles");
        ServerHttpRequest request = clean.getRequest().mutate().headers(h -> {
            h.set(CUSTOMER_ID, jwt.getSubject());
            String email = jwt.getClaimAsString("email");
            if (email != null) {
                h.set(CUSTOMER_EMAIL, email);
            }
            h.set(ROLES, roles == null ? "" : String.join(",", roles));
        }).build();
        return clean.mutate().request(request).build();
    }

    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE;
    }
}
