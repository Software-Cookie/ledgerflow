package com.ledgerflow.observability;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Arrays;
import java.util.Set;
import java.util.function.Consumer;
import java.util.stream.Collectors;

/**
 * Named places in the code where a test can make the JVM die instantly ({@code Runtime.halt}, no shutdown hooks),
 * exactly like {@code kill -9} or an OOM kill. Enabled only via the {@code ledgerflow.crash-points} system
 * property or {@code LEDGERFLOW_CRASH_POINTS} env var, e.g. {@code -Dledgerflow.crash-points=saga.after-commit}.
 *
 * <p>In-process tests can install a handler that throws instead of halting.</p>
 */
public final class CrashPoints {

    private static final Logger log = LoggerFactory.getLogger(CrashPoints.class);

    private static volatile Set<String> enabled = parse(
            System.getProperty("ledgerflow.crash-points", System.getenv().getOrDefault("LEDGERFLOW_CRASH_POINTS", "")));

    private static volatile Consumer<String> handler = name -> {
        log.error("CRASH POINT '{}' reached - halting JVM now (simulated kill -9)", name);
        Runtime.getRuntime().halt(137);
    };

    public static void hit(String name) {
        if (enabled.contains(name)) {
            handler.accept(name);
        }
    }

    /** Test hook: enable crash points and decide what "crash" means in this JVM. */
    public static void install(Set<String> names, Consumer<String> crashHandler) {
        enabled = Set.copyOf(names);
        handler = crashHandler;
    }

    public static void reset() {
        enabled = Set.of();
    }

    private static Set<String> parse(String value) {
        return Arrays.stream(value.split(",")).map(String::trim).filter(s -> !s.isEmpty()).collect(Collectors.toUnmodifiableSet());
    }

    private CrashPoints() {
    }
}
