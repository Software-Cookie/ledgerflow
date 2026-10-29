package com.ledgerflow.order.crash;

import com.ledgerflow.events.EventEnvelope;
import com.ledgerflow.events.EventJson;
import com.ledgerflow.events.Topics;
import com.ledgerflow.events.messages.InventoryMessages.ReleaseStock;
import com.ledgerflow.events.messages.InventoryMessages.ReserveStock;
import com.ledgerflow.events.messages.InventoryMessages.StockReleased;
import com.ledgerflow.events.messages.InventoryMessages.StockReserved;
import com.ledgerflow.events.messages.LedgerMessages.LedgerEntryPosted;
import com.ledgerflow.events.messages.LedgerMessages.LedgerEntryReversed;
import com.ledgerflow.events.messages.LedgerMessages.PostLedgerEntry;
import com.ledgerflow.events.messages.LedgerMessages.ReverseLedgerEntry;
import com.ledgerflow.events.messages.PaymentMessages.ChargePayment;
import com.ledgerflow.events.messages.PaymentMessages.PaymentRefunded;
import com.ledgerflow.events.messages.PaymentMessages.PaymentSucceeded;
import com.ledgerflow.events.messages.PaymentMessages.RefundPayment;
import com.ledgerflow.testsupport.KafkaTestSupport;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerRecord;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/** Stand-in inventory/payment/ledger services that answer every command with success after a delay. */
final class FakeParticipants implements AutoCloseable {

    private final KafkaConsumer<String, String> consumer;
    private final KafkaProducer<String, String> producer;
    private final long delayMs;
    private final Map<String, AtomicInteger> received = new ConcurrentHashMap<>();
    private final Thread thread;
    private volatile boolean running = true;

    FakeParticipants(String bootstrap, long delayMs) {
        this.consumer = KafkaTestSupport.consumer(bootstrap, List.of(Topics.INVENTORY_COMMANDS, Topics.PAYMENT_COMMANDS, Topics.LEDGER_COMMANDS));
        this.producer = KafkaTestSupport.producer(bootstrap);
        this.delayMs = delayMs;
        this.thread = new Thread(this::run, "fake-participants");
        this.thread.setDaemon(true);
        this.thread.start();
    }

    int received(String commandType) {
        AtomicInteger n = received.get(commandType);
        return n == null ? 0 : n.get();
    }

    private void run() {
        while (running) {
            for (ConsumerRecord<String, String> r : consumer.poll(Duration.ofMillis(100))) {
                EventEnvelope cmd = EventJson.readEnvelope(r.value());
                received.computeIfAbsent(cmd.eventType(), k -> new AtomicInteger()).incrementAndGet();
                if (delayMs > 0) {
                    sleep(delayMs);
                }
                Object reply = replyFor(cmd);
                if (reply == null) {
                    continue;
                }
                String topic = switch (cmd.eventType()) {
                    case "ReserveStock", "ReleaseStock" -> Topics.INVENTORY_EVENTS;
                    case "ChargePayment", "RefundPayment" -> Topics.PAYMENT_EVENTS;
                    default -> Topics.LEDGER_EVENTS;
                };
                EventEnvelope env = new EventEnvelope(UUID.randomUUID(), reply.getClass().getSimpleName(), 1, "Fake",
                        cmd.aggregateId(), 0, Instant.now(), cmd.correlationId(), cmd.eventId().toString(),
                        EventJson.mapper().valueToTree(reply));
                producer.send(new ProducerRecord<>(topic, cmd.aggregateId(), EventJson.write(env)));
            }
        }
    }

    private static Object replyFor(EventEnvelope cmd) {
        return switch (cmd.eventType()) {
            case "ReserveStock" -> {
                ReserveStock c = cmd.payloadAs(ReserveStock.class);
                yield new StockReserved(c.sagaId(), c.orderId(), Instant.now());
            }
            case "ReleaseStock" -> {
                ReleaseStock c = cmd.payloadAs(ReleaseStock.class);
                yield new StockReleased(c.sagaId(), c.orderId(), true);
            }
            case "ChargePayment" -> {
                ChargePayment c = cmd.payloadAs(ChargePayment.class);
                yield new PaymentSucceeded(c.sagaId(), c.orderId(), UUID.randomUUID(), "ch_fake", c.amountMinor(), c.currency());
            }
            case "RefundPayment" -> {
                RefundPayment c = cmd.payloadAs(RefundPayment.class);
                yield new PaymentRefunded(c.sagaId(), c.orderId(), null, 0, null);
            }
            case "PostLedgerEntry" -> {
                PostLedgerEntry c = cmd.payloadAs(PostLedgerEntry.class);
                yield new LedgerEntryPosted(c.sagaId(), c.orderId(), UUID.randomUUID(), c.kind());
            }
            case "ReverseLedgerEntry" -> {
                ReverseLedgerEntry c = cmd.payloadAs(ReverseLedgerEntry.class);
                yield new LedgerEntryReversed(c.sagaId(), c.orderId(), null);
            }
            default -> null;
        };
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Override
    public void close() {
        running = false;
        try {
            thread.join(5_000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        consumer.close();
        producer.close();
    }
}
