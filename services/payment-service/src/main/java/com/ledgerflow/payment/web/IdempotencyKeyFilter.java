package com.ledgerflow.payment.web;

import com.ledgerflow.payment.application.IdempotencyStore;
import com.ledgerflow.payment.application.IdempotencyStore.Begin;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.ContentCachingResponseWrapper;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * Idempotency-Key middleware for {@code POST /payments}.
 *
 * <p>A client that times out cannot know whether its payment went through. With this filter it simply retries with
 * the same {@code Idempotency-Key}: if the first attempt completed, the stored response is replayed
 * ({@code Idempotent-Replayed: true}) and no second charge happens. 5xx responses are not stored, so a request
 * that failed on our side can be retried for real.</p>
 */
@Component
public class IdempotencyKeyFilter extends OncePerRequestFilter {

    public static final String HEADER = "Idempotency-Key";

    private final IdempotencyStore store;

    public IdempotencyKeyFilter(IdempotencyStore store) {
        this.store = store;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !("POST".equals(request.getMethod()) && "/payments".equals(request.getRequestURI()));
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String key = request.getHeader(HEADER);
        if (key == null || key.isBlank() || key.length() > 255) {
            problem(response, HttpStatus.BAD_REQUEST, "Idempotency-Key header (1-255 chars) is required for POST /payments");
            return;
        }
        byte[] body = request.getInputStream().readAllBytes();
        String tenant = request.getHeader("X-Customer-Id") == null ? "anonymous" : request.getHeader("X-Customer-Id");
        String scopedKey = tenant + ":" + key;
        String hash = sha256(request.getMethod() + " " + request.getRequestURI() + "\n" + new String(body, StandardCharsets.UTF_8));

        Begin begin = store.begin(scopedKey, hash);
        switch (begin) {
            case Begin.Mismatch m -> problem(response, HttpStatus.UNPROCESSABLE_ENTITY,
                    "Idempotency-Key was already used with a different request body");
            case Begin.InProgress p -> problem(response, HttpStatus.CONFLICT,
                    "A request with this Idempotency-Key is still in progress; retry later");
            case Begin.Replay r -> {
                response.setStatus(r.status());
                response.setHeader("Idempotent-Replayed", "true");
                if (r.contentType() != null) {
                    response.setContentType(r.contentType());
                }
                if (r.body() != null) {
                    response.getOutputStream().write(r.body().getBytes(StandardCharsets.UTF_8));
                }
            }
            case Begin.Started s -> runAndRecord(request, response, chain, body, scopedKey);
        }
    }

    private void runAndRecord(HttpServletRequest request, HttpServletResponse response, FilterChain chain, byte[] body,
                              String scopedKey) throws IOException, ServletException {
        ContentCachingResponseWrapper wrapped = new ContentCachingResponseWrapper(response);
        try {
            chain.doFilter(new CachedBodyRequest(request, body), wrapped);
        } catch (IOException | ServletException | RuntimeException e) {
            store.abandon(scopedKey);
            throw e;
        }
        int status = wrapped.getStatus();
        if (status >= 500) {
            store.abandon(scopedKey);
        } else {
            store.complete(scopedKey, status, new String(wrapped.getContentAsByteArray(), StandardCharsets.UTF_8),
                    wrapped.getContentType());
        }
        wrapped.copyBodyToResponse();
    }

    private static void problem(HttpServletResponse response, HttpStatus status, String detail) throws IOException {
        response.setStatus(status.value());
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        String json = "{\"type\":\"about:blank\",\"title\":\"" + status.getReasonPhrase() + "\",\"status\":" + status.value()
                + ",\"detail\":\"" + detail.replace("\"", "'") + "\"}";
        response.getOutputStream().write(json.getBytes(StandardCharsets.UTF_8));
    }

    static String sha256(String s) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Lets the controller read the body we already consumed for hashing. */
    static final class CachedBodyRequest extends HttpServletRequestWrapper {
        private final byte[] body;

        CachedBodyRequest(HttpServletRequest request, byte[] body) {
            super(request);
            this.body = body;
        }

        @Override
        public ServletInputStream getInputStream() {
            ByteArrayInputStream in = new ByteArrayInputStream(body);
            return new ServletInputStream() {
                @Override
                public boolean isFinished() {
                    return in.available() == 0;
                }

                @Override
                public boolean isReady() {
                    return true;
                }

                @Override
                public void setReadListener(ReadListener listener) {
                    throw new UnsupportedOperationException();
                }

                @Override
                public int read() {
                    return in.read();
                }
            };
        }

        @Override
        public BufferedReader getReader() {
            return new BufferedReader(new InputStreamReader(getInputStream(), StandardCharsets.UTF_8));
        }
    }
}
