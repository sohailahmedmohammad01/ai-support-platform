package dev.supportplatform.audit;

import java.math.BigDecimal;
import java.time.ZoneOffset;
import java.util.List;
import java.util.function.Function;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

@Component
class AuditStore {

    private final JdbcClient db;
    private final TransactionTemplate transaction;

    AuditStore(JdbcClient db, TransactionTemplate transaction) {
        this.db = db;
        this.transaction = transaction;
    }

    record Totals(long requested, long paid, long rejected, BigDecimal paidAmount) {}

    /** Returns false if the event was recorded before. */
    boolean add(RefundEvent event) {
        return in(event.shop(), sql -> sql.sql("""
                INSERT INTO refund_events (event_id, shop, refund_id, type, item_name, reason, amount, by_whom, at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?) ON CONFLICT (event_id) DO NOTHING""")
                .params(event.eventId(), event.shop(), event.refundId(), event.type(), event.itemName(),
                        event.reason(), event.amount(), event.by(), event.at().atOffset(ZoneOffset.UTC))
                .update()) == 1;
    }

    List<RefundEvent> latest(String shop) {
        return in(shop, sql -> sql.sql("""
                SELECT event_id, type, shop, refund_id, item_name, reason, amount, by_whom AS by, at
                FROM refund_events WHERE shop = ? ORDER BY at DESC LIMIT 50""")
                .param(shop).query(RefundEvent.class).list());
    }

    Totals totals(String shop) {
        return in(shop, sql -> sql.sql("""
                SELECT count(*) FILTER (WHERE type = 'REFUND_REQUESTED') AS requested,
                       count(*) FILTER (WHERE type = 'REFUND_PAID') AS paid,
                       count(*) FILTER (WHERE type = 'REFUND_REJECTED') AS rejected,
                       coalesce(sum(amount) FILTER (WHERE type = 'REFUND_PAID'), 0) AS paid_amount
                FROM refund_events WHERE shop = ?""")
                .param(shop).query(Totals.class).single());
    }

    private <T> T in(String shop, Function<JdbcClient, T> work) {
        return transaction.execute(status -> {
            db.sql("SELECT set_config('app.shop', ?, true)").param(shop).query(String.class).single();
            return work.apply(db);
        });
    }
}
