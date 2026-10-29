package com.ledgerflow.gateway.web;

import com.ledgerflow.gateway.config.GatewayProperties;
import com.ledgerflow.gateway.security.TokenService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Demo login. Uses a constant-time password check and the same error for "no such user" and "wrong password". */
@RestController
@RequestMapping("/api/auth")
public class AuthController {

    public record LoginRequest(@NotBlank String username, @NotBlank String password) {
    }

    public record LoginResponse(String accessToken, String tokenType, Instant expiresAt, String customerId,
                                String username, String email, List<String> roles) {
    }

    /** Hash of a random password, compared when the user does not exist so timing does not reveal valid names. */
    private static final String DUMMY_HASH = "{bcrypt}$2a$10$dQglIVkwLi4CTBxTRSGdj.WzlIVD1NAojR2bTdvND7EUpbYxIlizi";

    private final GatewayProperties properties;
    private final TokenService tokens;
    private final PasswordEncoder encoder;

    public AuthController(GatewayProperties properties, TokenService tokens, PasswordEncoder encoder) {
        this.properties = properties;
        this.tokens = tokens;
        this.encoder = encoder;
    }

    @PostMapping("/login")
    public ResponseEntity<?> login(@Valid @RequestBody LoginRequest request) {
        Optional<GatewayProperties.User> user = properties.users().stream()
                .filter(u -> u.username().equalsIgnoreCase(request.username())).findFirst();
        boolean ok = encoder.matches(request.password(), user.map(GatewayProperties.User::passwordHash).orElse(DUMMY_HASH));
        if (user.isEmpty() || !ok) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of("error", "invalid_credentials"));
        }
        GatewayProperties.User u = user.get();
        TokenService.IssuedToken token = tokens.issue(u);
        return ResponseEntity.ok(new LoginResponse(token.token(), "Bearer", token.expiresAt(), u.customerId(), u.username(),
                u.email(), u.roles()));
    }

    @GetMapping("/me")
    public Map<String, Object> me(@AuthenticationPrincipal Jwt jwt) {
        return Map.of("customerId", jwt.getSubject(), "username", String.valueOf(jwt.getClaimAsString("username")),
                "email", String.valueOf(jwt.getClaimAsString("email")), "roles", jwt.getClaimAsStringList("roles"),
                "expiresAt", String.valueOf(jwt.getExpiresAt()));
    }
}
