package com.ledgerflow.inbox;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

@ConfigurationProperties("ledgerflow.consumer")
public class ConsumerProperties {

    private boolean enabled = true;
    /** Start the Kafka listener containers. Tests can switch them off and feed the dispatcher directly. */
    private boolean listenersEnabled = true;
    /** Logical consumer name: consumer group, inbox key, retry/DLQ topic names. Defaults to the app name. */
    private String name;
    /** Topics to consume. */
    private List<String> topics = new ArrayList<>();
    /** Listener threads for the main topics (keep at or below the partition count). */
    private int concurrency = 6;
    /** Delay before each retry level; after the last one the message goes to the DLQ. */
    private List<Duration> retryDelays = new ArrayList<>(List.of(Duration.ofSeconds(1), Duration.ofSeconds(10), Duration.ofSeconds(60)));
    private int retryTopicPartitions = 3;
    /** How long processed_event rows are kept (must exceed the longest possible redelivery window). */
    private Duration inboxRetention = Duration.ofDays(14);

    public boolean isEnabled() { return enabled; }
    public boolean isListenersEnabled() { return listenersEnabled; }
    public void setListenersEnabled(boolean listenersEnabled) { this.listenersEnabled = listenersEnabled; }
    public void setEnabled(boolean enabled) { this.enabled = enabled; }
    public String getName() { return name; }
    public void setName(String name) { this.name = name; }
    public List<String> getTopics() { return topics; }
    public void setTopics(List<String> topics) { this.topics = topics; }
    public int getConcurrency() { return concurrency; }
    public void setConcurrency(int concurrency) { this.concurrency = concurrency; }
    public List<Duration> getRetryDelays() { return retryDelays; }
    public void setRetryDelays(List<Duration> retryDelays) { this.retryDelays = retryDelays; }
    public int getRetryTopicPartitions() { return retryTopicPartitions; }
    public void setRetryTopicPartitions(int retryTopicPartitions) { this.retryTopicPartitions = retryTopicPartitions; }
    public Duration getInboxRetention() { return inboxRetention; }
    public void setInboxRetention(Duration inboxRetention) { this.inboxRetention = inboxRetention; }
}
