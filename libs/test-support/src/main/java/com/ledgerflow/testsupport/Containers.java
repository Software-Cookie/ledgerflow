package com.ledgerflow.testsupport;

import org.springframework.test.context.DynamicPropertyRegistry;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.redpanda.RedpandaContainer;
import org.testcontainers.utility.DockerImageName;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * One Postgres, one Redpanda and one Redis per test JVM (singleton containers). Each test class asks for its own
 * fresh database so tests stay isolated without paying container start-up again.
 */
public final class Containers {

    public static final String POSTGRES_IMAGE = "postgres:16-alpine";
    public static final String REDPANDA_IMAGE = "redpandadata/redpanda:v25.3.18";
    public static final String REDIS_IMAGE = "redis:7.4-alpine";

    private static final AtomicInteger DB_COUNTER = new AtomicInteger();
    private static PostgreSQLContainer<?> postgres;
    private static RedpandaContainer redpanda;
    private static GenericContainer<?> redis;

    public static synchronized PostgreSQLContainer<?> postgres() {
        if (postgres == null) {
            postgres = new PostgreSQLContainer<>(DockerImageName.parse(POSTGRES_IMAGE))
                    .withDatabaseName("ledgerflow")
                    .withUsername("ledgerflow")
                    .withPassword("ledgerflow")
                    .withCommand("postgres", "-c", "max_connections=400", "-c", "fsync=off");
            postgres.start();
        }
        return postgres;
    }

    public static synchronized RedpandaContainer redpanda() {
        if (redpanda == null) {
            redpanda = new RedpandaContainer(REDPANDA_IMAGE);
            redpanda.start();
        }
        return redpanda;
    }

    public static synchronized GenericContainer<?> redis() {
        if (redis == null) {
            redis = new GenericContainer<>(DockerImageName.parse(REDIS_IMAGE)).withExposedPorts(6379);
            redis.start();
        }
        return redis;
    }

    /** Creates a brand-new empty database in the shared Postgres container and returns its JDBC URL. */
    public static String newDatabase(String prefix) {
        PostgreSQLContainer<?> pg = postgres();
        String name = (prefix + "_" + DB_COUNTER.incrementAndGet() + "_" + ProcessHandle.current().pid())
                .toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_]", "_");
        try (Connection c = DriverManager.getConnection(pg.getJdbcUrl(), pg.getUsername(), pg.getPassword());
             Statement st = c.createStatement()) {
            st.execute("CREATE DATABASE " + name);
        } catch (SQLException e) {
            throw new IllegalStateException("Cannot create database " + name, e);
        }
        return pg.getJdbcUrl().replace("/ledgerflow", "/" + name);
    }

    /** Registers datasource properties for a fresh database. */
    public static void registerDatabase(DynamicPropertyRegistry registry, String prefix) {
        String url = newDatabase(prefix);
        registry.add("spring.datasource.url", () -> url);
        registry.add("spring.datasource.username", () -> postgres().getUsername());
        registry.add("spring.datasource.password", () -> postgres().getPassword());
    }

    public static void registerKafka(DynamicPropertyRegistry registry) {
        registry.add("spring.kafka.bootstrap-servers", () -> redpanda().getBootstrapServers());
    }

    public static void registerRedis(DynamicPropertyRegistry registry) {
        registry.add("spring.data.redis.host", () -> redis().getHost());
        registry.add("spring.data.redis.port", () -> redis().getMappedPort(6379));
    }

    private Containers() {
    }
}
