package com.ledgerflow.gateway.security;

import com.ledgerflow.gateway.config.GatewayProperties;
import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import org.springframework.stereotype.Component;

import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.Date;
import java.util.UUID;

/** Issues HS256 JWTs for the demo login. Validation is done by Spring Security's resource server. */
@Component
public class TokenService {

    public static final String ISSUER = "ledgerflow-gateway";

    public record IssuedToken(String token, Instant expiresAt) {
    }

    private final GatewayProperties properties;
    private final Clock clock;

    public TokenService(GatewayProperties properties) {
        this.properties = properties;
        this.clock = Clock.systemUTC();
    }

    public SecretKey key() {
        return new SecretKeySpec(properties.jwtSecret().getBytes(StandardCharsets.UTF_8), "HmacSHA256");
    }

    public IssuedToken issue(GatewayProperties.User user) {
        Instant now = clock.instant();
        Instant exp = now.plus(properties.tokenTtl());
        JWTClaimsSet claims = new JWTClaimsSet.Builder()
                .issuer(ISSUER)
                .subject(user.customerId())
                .jwtID(UUID.randomUUID().toString())
                .claim("username", user.username())
                .claim("email", user.email())
                .claim("roles", user.roles())
                .issueTime(Date.from(now))
                .expirationTime(Date.from(exp))
                .build();
        try {
            SignedJWT jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256), claims);
            jwt.sign(new MACSigner(key()));
            return new IssuedToken(jwt.serialize(), exp);
        } catch (JOSEException e) {
            throw new IllegalStateException("Cannot sign JWT", e);
        }
    }
}
