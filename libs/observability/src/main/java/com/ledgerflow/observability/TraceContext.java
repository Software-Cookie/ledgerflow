package com.ledgerflow.observability;

import io.opentelemetry.api.GlobalOpenTelemetry;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.Scope;
import io.opentelemetry.context.propagation.TextMapGetter;

import java.util.HashMap;
import java.util.Map;

/**
 * Captures and restores W3C trace context ({@code traceparent}).
 *
 * <p>Why this exists: the OpenTelemetry Java agent propagates context through HTTP and Kafka automatically, but
 * the transactional outbox breaks the chain - the event is published later, by a different thread (the relay).
 * We store the {@code traceparent} next to the outbox row and make it current again while publishing, so the
 * whole saga still shows up as one trace in Jaeger. Without the agent these calls are cheap no-ops.</p>
 */
public final class TraceContext {

    private static final TextMapGetter<Map<String, String>> GETTER = new TextMapGetter<>() {
        @Override
        public Iterable<String> keys(Map<String, String> carrier) {
            return carrier.keySet();
        }

        @Override
        public String get(Map<String, String> carrier, String key) {
            return carrier == null ? null : carrier.get(key);
        }
    };

    /** Returns the current context as headers (e.g. {@code traceparent}); empty when tracing is off. */
    public static Map<String, String> capture() {
        Map<String, String> headers = new HashMap<>();
        GlobalOpenTelemetry.getPropagators().getTextMapPropagator()
                .inject(Context.current(), headers, (carrier, key, value) -> carrier.put(key, value));
        return headers;
    }

    /** Makes the context described by {@code headers} current. Close the returned scope when done. */
    public static Scope restore(Map<String, String> headers) {
        if (headers == null || headers.isEmpty()) {
            return Scope.noop();
        }
        Context extracted = GlobalOpenTelemetry.getPropagators().getTextMapPropagator()
                .extract(Context.root(), headers, GETTER);
        return extracted.makeCurrent();
    }

    private TraceContext() {
    }
}
