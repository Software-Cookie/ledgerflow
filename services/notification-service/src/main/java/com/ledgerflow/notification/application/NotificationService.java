package com.ledgerflow.notification.application;

import com.ledgerflow.events.EventEnvelope;
import com.ledgerflow.events.messages.OrderMessages.OrderStatusChanged;
import com.ledgerflow.notification.domain.NotificationTemplates;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.mail.internet.MimeMessage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Service
public class NotificationService {

    public record Notification(UUID id, UUID eventId, UUID orderId, String customerId, String recipient, String subject,
                               String status, int attempts, String lastError, Instant createdAt, Instant sentAt) {
    }

    private record Claimed(UUID id, UUID eventId, String recipient, String subject, String body) {
    }

    private static final Logger log = LoggerFactory.getLogger(NotificationService.class);
    private static final int MAX_ATTEMPTS = 5;

    private final JdbcTemplate jdbc;
    private final JavaMailSender mail;
    private final TransactionTemplate tx;
    private final Clock clock;
    private final MeterRegistry meters;
    private final String from;

    public NotificationService(JdbcTemplate jdbc, JavaMailSender mail, TransactionTemplate tx, Clock clock,
                               MeterRegistry meters, @Value("${ledgerflow.notifications.from:no-reply@ledgerflow.local}") String from) {
        this.jdbc = jdbc;
        this.mail = mail;
        this.tx = tx;
        this.clock = clock;
        this.meters = meters;
        this.from = from;
    }

    /** Runs in the inbox transaction: records the notification exactly once per event. */
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean record(EventEnvelope event) {
        OrderStatusChanged e = event.payloadAs(OrderStatusChanged.class);
        return NotificationTemplates.forEvent(e).map(m -> jdbc.update("""
                        INSERT INTO notification (id, event_id, order_id, customer_id, recipient, subject, body, status, created_at)
                        VALUES (?, ?, ?, ?, ?, ?, ?, 'PENDING', ?) ON CONFLICT (event_id) DO NOTHING""",
                UUID.randomUUID(), event.eventId(), e.orderId(), e.customerId(), m.recipient(), m.subject(), m.body(),
                Timestamp.from(clock.instant())) == 1).orElse(false);
    }

    /**
     * Claim (tx) -> send over SMTP (no tx) -> mark sent (tx). A sender that dies after sending but before marking
     * leaves the claim to expire; the retry sends again with the same Message-ID, which mail systems use to
     * recognise the duplicate. At-least-once delivery, but never a lost e-mail.
     */
    @Scheduled(fixedDelayString = "${ledgerflow.notifications.send-interval:PT1S}")
    public int sendPending() {
        List<Claimed> batch = tx.execute(s -> jdbc.query("""
                UPDATE notification SET status = 'SENDING', claimed_at = ?, attempts = attempts + 1
                WHERE id IN (SELECT id FROM notification
                             WHERE status = 'PENDING' OR (status = 'SENDING' AND claimed_at < ?)
                             ORDER BY created_at LIMIT 20 FOR UPDATE SKIP LOCKED)
                RETURNING id, event_id, recipient, subject, body""",
                (rs, i) -> new Claimed(rs.getObject("id", UUID.class), rs.getObject("event_id", UUID.class),
                        rs.getString("recipient"), rs.getString("subject"), rs.getString("body")),
                Timestamp.from(clock.instant()), Timestamp.from(clock.instant().minus(Duration.ofMinutes(1)))));
        int sent = 0;
        for (Claimed n : batch == null ? List.<Claimed>of() : batch) {
            try {
                MimeMessage message = mail.createMimeMessage();
                MimeMessageHelper helper = new MimeMessageHelper(message, false, "UTF-8");
                helper.setFrom(from);
                helper.setTo(n.recipient());
                helper.setSubject(n.subject());
                helper.setText(n.body(), false);
                message.saveChanges();
                message.setHeader("Message-ID", "<" + n.eventId() + "@ledgerflow.local>");
                mail.send(message);
                jdbc.update("UPDATE notification SET status = 'SENT', sent_at = ?, last_error = NULL WHERE id = ?",
                        Timestamp.from(clock.instant()), n.id());
                meters.counter("ledgerflow.notifications", "outcome", "sent").increment();
                sent++;
            } catch (Exception e) {
                log.warn("Sending notification {} failed: {}", n.id(), e.getMessage());
                jdbc.update("""
                        UPDATE notification SET status = CASE WHEN attempts >= ? THEN 'FAILED' ELSE 'PENDING' END, last_error = ?
                        WHERE id = ?""", MAX_ATTEMPTS, String.valueOf(e.getMessage()), n.id());
                meters.counter("ledgerflow.notifications", "outcome", "error").increment();
            }
        }
        return sent;
    }

    public List<Notification> recent(String customerId, int limit) {
        String where = customerId == null ? "" : " WHERE customer_id = ?";
        Object[] args = customerId == null ? new Object[]{limit} : new Object[]{customerId, limit};
        return jdbc.query("SELECT * FROM notification" + where + " ORDER BY created_at DESC LIMIT ?", (rs, i) -> new Notification(
                rs.getObject("id", UUID.class), rs.getObject("event_id", UUID.class), rs.getObject("order_id", UUID.class),
                rs.getString("customer_id"), rs.getString("recipient"), rs.getString("subject"), rs.getString("status"),
                rs.getInt("attempts"), rs.getString("last_error"), rs.getTimestamp("created_at").toInstant(),
                rs.getTimestamp("sent_at") == null ? null : rs.getTimestamp("sent_at").toInstant()), args);
    }

    public Map<String, Long> countsByStatus() {
        return jdbc.query("SELECT status, count(*) FROM notification GROUP BY status", rs -> {
            Map<String, Long> m = new java.util.TreeMap<>();
            while (rs.next()) {
                m.put(rs.getString(1), rs.getLong(2));
            }
            return m;
        });
    }
}
