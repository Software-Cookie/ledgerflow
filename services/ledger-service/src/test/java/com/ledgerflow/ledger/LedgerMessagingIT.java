package com.ledgerflow.ledger;

import com.ledgerflow.events.EventEnvelope;
import com.ledgerflow.events.EventJson;
import com.ledgerflow.events.Topics;
import com.ledgerflow.events.messages.LedgerMessages;
import com.ledgerflow.events.messages.LedgerMessages.LedgerEntryPosted;
import com.ledgerflow.events.messages.LedgerMessages.LedgerEntryReversed;
import com.ledgerflow.events.messages.LedgerMessages.PostLedgerEntry;
import com.ledgerflow.events.messages.LedgerMessages.ReverseLedgerEntry;
import com.ledgerflow.ledger.persistence.LedgerRepository;
import com.ledgerflow.testsupport.Containers;
import com.ledgerflow.testsupport.KafkaTestSupport;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Command in through Kafka, reply out through the outbox: the real participant loop of the saga. */
class LedgerMessagingIT extends LedgerTestBase {

    @Autowired LedgerRepository repo;
    @Autowired MockMvc mvc;

    @Test
    void postCommandIsAnsweredOnceEvenWhenDeliveredTwice() throws Exception {
        UUID saga = UUID.randomUUID();
        UUID order = UUID.randomUUID();
        String command = envelope("PostLedgerEntry", order, saga,
                new PostLedgerEntry(saga, order, LedgerMessages.KIND_CAPTURE, "alice", "msg-acme", 2_000, "USD"));

        try (KafkaConsumer<String, String> replies = KafkaTestSupport.consumer(bootstrap(), List.of(Topics.LEDGER_EVENTS))) {
            KafkaTestSupport.send(bootstrap(), Topics.LEDGER_COMMANDS, order.toString(), command, Map.of());
            KafkaTestSupport.send(bootstrap(), Topics.LEDGER_COMMANDS, order.toString(), command, Map.of()); // duplicate

            List<ConsumerRecord<String, String>> got = KafkaTestSupport.await(replies, r -> r.key().equals(order.toString()), 1, Duration.ofSeconds(30));
            assertThat(got).hasSize(1);
            EventEnvelope reply = EventJson.readEnvelope(got.get(0).value());
            assertThat(reply.eventType()).isEqualTo("LedgerEntryPosted");
            assertThat(reply.correlationId()).isEqualTo(saga.toString());
            assertThat(reply.payloadAs(LedgerEntryPosted.class).kind()).isEqualTo("CAPTURE");
            // the duplicate is skipped by the inbox: no second reply
            assertThat(KafkaTestSupport.await(replies, r -> r.key().equals(order.toString()), 1, Duration.ofSeconds(3))).isEmpty();
        }
        assertThat(repo.entries(order, 10)).hasSize(1);

        mvc.perform(get("/ledger/entries").param("orderId", order.toString())).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].lines.length()").value(3));
        mvc.perform(get("/ledger/accounts")).andExpect(status().isOk());
        mvc.perform(get("/ledger/trial-balance")).andExpect(status().isOk());
        mvc.perform(get("/ledger/accounts/merchant:msg-acme:USD/statement")).andExpect(status().isOk())
                .andExpect(jsonPath("$.account.balanceMinor").value(1_942));
        mvc.perform(post("/ledger/accounts/merchant:msg-acme:USD/freeze")).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("FROZEN"));
        mvc.perform(post("/ledger/accounts/merchant:msg-acme:USD/unfreeze")).andExpect(status().isOk());
        mvc.perform(get("/ledger/accounts/nope/statement")).andExpect(status().isNotFound());
        mvc.perform(post("/ledger/accounts/nope/freeze")).andExpect(status().isNotFound());
    }

    @Test
    void reverseCommandProducesReversedReply() {
        UUID saga = UUID.randomUUID();
        UUID order = UUID.randomUUID();
        try (KafkaConsumer<String, String> replies = KafkaTestSupport.consumer(bootstrap(), List.of(Topics.LEDGER_EVENTS))) {
            KafkaTestSupport.send(bootstrap(), Topics.LEDGER_COMMANDS, order.toString(),
                    envelope("ReverseLedgerEntry", order, saga, new ReverseLedgerEntry(saga, order, "timeout")), Map.of());
            List<ConsumerRecord<String, String>> got = KafkaTestSupport.await(replies, r -> r.key().equals(order.toString()), 1, Duration.ofSeconds(30));
            EventEnvelope reply = EventJson.readEnvelope(got.get(0).value());
            assertThat(reply.eventType()).isEqualTo("LedgerEntryReversed");
            assertThat(reply.payloadAs(LedgerEntryReversed.class).reversalEntryId()).isNull();
        }
    }

    private static String envelope(String type, UUID order, UUID saga, Object payload) {
        return EventJson.write(new EventEnvelope(UUID.randomUUID(), type, 1, "Order", order.toString(), 0, Instant.now(),
                saga.toString(), null, EventJson.mapper().valueToTree(payload)));
    }

    private static String bootstrap() {
        return Containers.redpanda().getBootstrapServers();
    }
}
