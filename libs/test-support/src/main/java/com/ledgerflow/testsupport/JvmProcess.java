package com.ledgerflow.testsupport;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

/**
 * Runs a Spring Boot application in a separate JVM so a test can really kill it ({@code kill -9} semantics via
 * {@link Process#destroyForcibly()}) and start it again. This is how crash-recovery claims are proven.
 */
public final class JvmProcess implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(JvmProcess.class);

    private final String name;
    private final List<String> command;
    private final List<String> output = new CopyOnWriteArrayList<>();
    private Process process;

    private JvmProcess(String name, List<String> command) {
        this.name = name;
        this.command = command;
    }

    /** Fast start-up flags (C1 only): right for crash tests, wrong for benchmarks. */
    public static final List<String> FAST_START = List.of("-Xmx384m", "-XX:TieredStopAtLevel=1");
    /** Full JIT: use when measuring throughput or latency. */
    public static final List<String> PERFORMANCE = List.of("-Xmx512m", "-XX:+UseG1GC");

    /** Launches {@code mainClass} using the current test classpath. */
    public static JvmProcess ofMainClass(String name, String mainClass, Map<String, String> systemProperties) {
        List<String> cmd = baseCommand(FAST_START, systemProperties);
        cmd.add("-cp");
        cmd.add(System.getProperty("java.class.path"));
        cmd.add(mainClass);
        return new JvmProcess(name, cmd);
    }

    /** Launches an executable jar (Spring Boot fat jar). */
    public static JvmProcess ofJar(String name, File jar, Map<String, String> systemProperties) {
        return ofJar(name, jar, PERFORMANCE, systemProperties);
    }

    public static JvmProcess ofJar(String name, File jar, List<String> jvmArgs, Map<String, String> systemProperties) {
        List<String> cmd = baseCommand(jvmArgs, systemProperties);
        cmd.add("-jar");
        cmd.add(jar.getAbsolutePath());
        return new JvmProcess(name, cmd);
    }

    private static List<String> baseCommand(List<String> jvmArgs, Map<String, String> systemProperties) {
        List<String> cmd = new ArrayList<>();
        cmd.add(System.getProperty("java.home") + File.separator + "bin" + File.separator + "java");
        cmd.addAll(jvmArgs);
        cmd.add("-Duser.timezone=UTC");
        systemProperties.forEach((k, v) -> cmd.add("-D" + k + "=" + v));
        return cmd;
    }

    public JvmProcess start() {
        try {
            process = new ProcessBuilder(command).redirectErrorStream(true).start();
        } catch (IOException e) {
            throw new IllegalStateException("Cannot start " + name, e);
        }
        Thread pump = new Thread(() -> {
            try (BufferedReader r = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = r.readLine()) != null) {
                    output.add(line);
                    if (Boolean.getBoolean("ledgerflow.test.showChildOutput") || "true".equals(System.getenv("LEDGERFLOW_SHOW_CHILD_OUTPUT"))) {
                        System.out.println("[" + name + "] " + line);
                    }
                }
            } catch (IOException ignored) {
                // process ended
            }
        }, name + "-stdout");
        pump.setDaemon(true);
        pump.start();
        return this;
    }

    /** Waits until a line containing {@code marker} is printed (e.g. "Started OrderServiceApplication"). */
    public JvmProcess awaitLog(String marker, Duration timeout) {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (System.nanoTime() < deadline) {
            if (output.stream().anyMatch(l -> l.contains(marker))) {
                return this;
            }
            if (!process.isAlive()) {
                throw new IllegalStateException(name + " exited with " + process.exitValue() + " before '" + marker
                        + "'. Last output:\n" + tail(60));
            }
            sleep(100);
        }
        throw new IllegalStateException(name + " did not log '" + marker + "' within " + timeout + ". Last output:\n" + tail(60));
    }

    /** Waits for the process to exit on its own (e.g. after a crash point halted it). Returns the exit code. */
    public int awaitExit(Duration timeout) {
        try {
            if (!process.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS)) {
                throw new IllegalStateException(name + " still running after " + timeout + "\n" + tail(40));
            }
            return process.exitValue();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    /** Hard kill, like {@code kill -9} or a pod OOM kill: no shutdown hooks, no graceful close. */
    public void kill() {
        if (process != null && process.isAlive()) {
            log.info("Killing {} (pid {})", name, process.pid());
            process.destroyForcibly();
            try {
                process.waitFor(10, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    public boolean isAlive() {
        return process != null && process.isAlive();
    }

    public String tail(int lines) {
        int from = Math.max(0, output.size() - lines);
        return String.join("\n", output.subList(from, output.size()));
    }

    public List<String> output() {
        return List.copyOf(output);
    }

    @Override
    public void close() {
        kill();
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
