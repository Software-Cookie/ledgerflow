package com.ledgerflow.events;

/** Kafka record header names used across LedgerFlow. */
public final class EventHeaders {
    public static final String EVENT_ID = "lf-event-id";
    public static final String EVENT_TYPE = "lf-event-type";
    public static final String SCHEMA_VERSION = "lf-schema-version";
    public static final String TRACEPARENT = "traceparent";
    public static final String TRACESTATE = "tracestate";

    /** Retry bookkeeping (set when a record is forwarded to a retry or dead-letter topic). */
    public static final String ORIGINAL_TOPIC = "lf-original-topic";
    public static final String ATTEMPT = "lf-attempt";
    public static final String DUE_AT = "lf-due-at";
    public static final String LAST_ERROR = "lf-last-error";

    private EventHeaders() {
    }
}
