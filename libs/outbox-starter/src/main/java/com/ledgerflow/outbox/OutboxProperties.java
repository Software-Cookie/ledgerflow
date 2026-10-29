package com.ledgerflow.outbox;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

@ConfigurationProperties("ledgerflow.outbox")
public class OutboxProperties {

    /** Validate every payload against its JSON Schema before it is written. */
    private boolean validateSchemas = true;

    private final Relay relay = new Relay();
    private final Topics topics = new Topics();
    private final SchemaRegistry schemaRegistry = new SchemaRegistry();

    public static class Relay {
        /** Run the background relay. Tests switch it off and call {@code relayOnce()} by hand. */
        private boolean enabled = true;
        /** Max wait between polls; a commit wakes the relay up immediately anyway. */
        private Duration pollInterval = Duration.ofMillis(250);
        private int batchSize = 200;
        /** How long to wait for broker acks before giving up on a batch. */
        private Duration sendTimeout = Duration.ofSeconds(15);
        /** Postgres advisory lock id: only one relay per database publishes, so order is preserved. */
        private long lockKey = 7_277_274L;
        /** Sent rows older than this are deleted. */
        private Duration retention = Duration.ofDays(3);
        private Duration cleanupInterval = Duration.ofMinutes(30);

        public boolean isEnabled() { return enabled; }
        public void setEnabled(boolean enabled) { this.enabled = enabled; }
        public Duration getPollInterval() { return pollInterval; }
        public void setPollInterval(Duration pollInterval) { this.pollInterval = pollInterval; }
        public int getBatchSize() { return batchSize; }
        public void setBatchSize(int batchSize) { this.batchSize = batchSize; }
        public Duration getSendTimeout() { return sendTimeout; }
        public void setSendTimeout(Duration sendTimeout) { this.sendTimeout = sendTimeout; }
        public long getLockKey() { return lockKey; }
        public void setLockKey(long lockKey) { this.lockKey = lockKey; }
        public Duration getRetention() { return retention; }
        public void setRetention(Duration retention) { this.retention = retention; }
        public Duration getCleanupInterval() { return cleanupInterval; }
        public void setCleanupInterval(Duration cleanupInterval) { this.cleanupInterval = cleanupInterval; }
    }

    public static class Topics {
        /** Create the LedgerFlow topics at startup (idempotent). */
        private boolean create = true;
        private int partitions = 6;
        private short replicationFactor = 1;

        public boolean isCreate() { return create; }
        public void setCreate(boolean create) { this.create = create; }
        public int getPartitions() { return partitions; }
        public void setPartitions(int partitions) { this.partitions = partitions; }
        public short getReplicationFactor() { return replicationFactor; }
        public void setReplicationFactor(short replicationFactor) { this.replicationFactor = replicationFactor; }
    }

    public static class SchemaRegistry {
        /** e.g. http://redpanda:8081. Empty = do not register schemas. */
        private String url = "";
        /** Refuse to start if a schema is incompatible with what is registered. */
        private boolean failOnIncompatible = true;
        private String compatibility = "BACKWARD";

        public String getUrl() { return url; }
        public void setUrl(String url) { this.url = url; }
        public boolean isFailOnIncompatible() { return failOnIncompatible; }
        public void setFailOnIncompatible(boolean failOnIncompatible) { this.failOnIncompatible = failOnIncompatible; }
        public String getCompatibility() { return compatibility; }
        public void setCompatibility(String compatibility) { this.compatibility = compatibility; }
    }

    public boolean isValidateSchemas() { return validateSchemas; }
    public void setValidateSchemas(boolean validateSchemas) { this.validateSchemas = validateSchemas; }
    public Relay getRelay() { return relay; }
    public Topics getTopics() { return topics; }
    public SchemaRegistry getSchemaRegistry() { return schemaRegistry; }
}
