package dev.supportplatform.orders;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Sends saved events to Kafka. An event is marked as sent only after Kafka confirms it, so none is lost.
 * One can arrive twice, if the service stops between the two steps. The receiver ignores repeats.
 */
@Component
class OutboxRelay {

    static final String TOPIC = "refund-events";
    private static final int BATCH = 100;
    private static final Logger log = LoggerFactory.getLogger(OutboxRelay.class);

    private final JdbcClient db;
    private final TransactionTemplate transaction;
    private final KafkaTemplate<String, String> kafka;

    OutboxRelay(JdbcClient db, TransactionTemplate transaction, KafkaTemplate<String, String> kafka) {
        this.db = db;
        this.transaction = transaction;
        this.kafka = kafka;
    }

    private record Row(long seq, String shop, long refundId, String event) {}

    @Scheduled(initialDelayString = "${orders.publish-every}", fixedDelayString = "${orders.publish-every}")
    void run() {
        try {
            while (publish() == BATCH) {}
        } catch (RuntimeException e) {
            log.warn("Refund events are waiting, because Kafka or the database can't be reached: {}", e.getMessage());
        }
    }

    /** Sends the oldest waiting events and returns how many. */
    int publish() {
        return transaction.execute(status -> {
            db.sql("SET LOCAL ROLE orders_relay").update();
            // Only one copy of this service sends at a time, which keeps the events in order.
            if (!db.sql("SELECT pg_try_advisory_xact_lock(hashtext('orders.outbox'))").query(Boolean.class).single()) {
                return 0;
            }
            List<Row> rows = db.sql(
                    "SELECT seq, shop, refund_id, event FROM outbox WHERE sent_at IS NULL ORDER BY seq LIMIT ?")
                    .param(BATCH).query(Row.class).list();
            if (rows.isEmpty()) {
                return 0;
            }
            List<CompletableFuture<?>> sending = new ArrayList<>();
            for (Row row : rows) {
                // The same key means the same partition, so one refund's events stay in order.
                CompletableFuture<?> sent = kafka.send(TOPIC, row.shop() + ":" + row.refundId(), row.event());
                if (sent.isCompletedExceptionally()) {
                    sent.join(); // Kafka is down. Stop here instead of waiting again for every row.
                }
                sending.add(sent);
            }
            sending.forEach(CompletableFuture::join);
            db.sql("UPDATE outbox SET sent_at = now() WHERE seq IN (:sent)")
                    .param("sent", rows.stream().map(Row::seq).toList()).update();
            return rows.size();
        });
    }
}
