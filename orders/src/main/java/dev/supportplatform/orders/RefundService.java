package dev.supportplatform.orders;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Service;

@Service
class RefundService {

    enum Status { WAITING, PAID, REJECTED }

    record Refund(
            long id,
            String customer,
            String orderId,
            String itemId,
            String itemName,
            Reason reason,
            BigDecimal amount,
            String customerMessage,
            Status status,
            LocalDateTime requestedAt,
            String decidedBy) {}

    private static final String SELECT = """
            SELECT r.id, o.customer, o.id AS order_id, i.id AS item_id, i.name AS item_name, r.reason,
                   r.amount, r.customer_message, r.status, r.requested_at, r.decided_by
            FROM refunds r JOIN items i ON i.shop = r.shop AND i.id = r.item_id
            JOIN orders o ON o.shop = i.shop AND o.id = i.order_id
            WHERE r.shop = ?
            """;

    private final ShopDb db;
    private final OrderStore orders;
    private final RefundPolicy policy;
    private final ActivityLog log;
    private final Outbox outbox;
    private final Clock clock;

    RefundService(ShopDb db, OrderStore orders, RefundPolicy policy, ActivityLog log, Outbox outbox,
            Clock clock) {
        this.db = db;
        this.orders = orders;
        this.policy = policy;
        this.log = log;
        this.outbox = outbox;
        this.clock = clock;
    }

    /** What happened to a request: either a refund (new or already there), or why there is none. */
    record Outcome(Refund refund, boolean isNew, RefundPolicy.Decision decision) {}

    Outcome check(
            String shop, String customer, String orderId, String itemId, String itemName, Reason reason) {
        Optional<Order> order = orders.find(shop, customer, orderId);
        Optional<Order.Item> item = order.flatMap(
                o -> o.items().stream().filter(i -> i.id().equals(itemId)).findFirst());
        if (item.isEmpty()) {
            // The same answer whether it doesn't exist or belongs to someone else.
            return new Outcome(null, false, new RefundPolicy.Decision(
                    false, BigDecimal.ZERO, "No such item in this customer's orders."));
        }
        // The AI sometimes picks the number of a different item. Asking for the name too catches that.
        if (!item.get().name().equalsIgnoreCase(itemName.strip())) {
            return new Outcome(null, false, new RefundPolicy.Decision(false, BigDecimal.ZERO,
                    "Item " + itemId + " is " + item.get().name() + ", not " + itemName
                            + ". Use the itemId of the item the customer means."));
        }
        Optional<Refund> existing = ofItem(shop, itemId);
        if (existing.isPresent()) {
            return new Outcome(existing.get(), false, null);
        }
        return new Outcome(null, false,
                policy.check(order.get(), item.get(), reason, LocalDate.now(clock), orders.rules(shop)));
    }

    /** Creates a refund that waits for a person. Asking again returns the same refund. */
    Outcome request(String shop, String customer, String orderId, String itemId, String itemName, Reason reason,
            String message) {
        Outcome outcome = check(shop, customer, orderId, itemId, itemName, reason);
        if (outcome.refund() != null || !outcome.decision().allowed()) {
            return outcome;
        }
        return db.in(shop, sql -> {
            int added = sql.sql("""
                    INSERT INTO refunds (shop, item_id, reason, amount, customer_message, status, requested_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?) ON CONFLICT (shop, item_id) DO NOTHING""")
                    .params(shop, itemId, reason.name(), outcome.decision().amount(),
                            message.length() <= 1000 ? message : message.substring(0, 1000),
                            Status.WAITING.name(), LocalDateTime.now(clock))
                    .update();
            Refund refund = ofItem(shop, itemId).orElseThrow();
            if (added == 1) {
                outbox.add(shop, "REFUND_REQUESTED", refund, customer);
            }
            return new Outcome(refund, added == 1, null);
        });
    }

    /** Pays or rejects a waiting refund. Returns nothing if it was already decided or doesn't exist. */
    Optional<Refund> decide(String shop, long id, boolean approve, String lead) {
        LocalDateTime now = LocalDateTime.now(clock);
        return db.in(shop, sql -> {
            // The WHERE makes this safe when two people click at the same time: only one of them wins.
            int changed = sql.sql("""
                    UPDATE refunds SET status = ?, decided_by = ?, decided_at = ?
                    WHERE shop = ? AND id = ? AND status = 'WAITING'""")
                    .params((approve ? Status.PAID : Status.REJECTED).name(), lead, now, shop, id)
                    .update();
            if (changed == 0) {
                return Optional.empty();
            }
            Refund refund = sql.sql(SELECT + "AND r.id = ?").params(shop, id).query(Refund.class).single();
            if (approve) {
                sql.sql("INSERT INTO payments (shop, refund_id, amount, paid_at) VALUES (?, ?, ?, ?)")
                        .params(shop, id, refund.amount(), now)
                        .update();
            }
            log.add(shop, lead, approve ? "approve_refund" : "reject_refund",
                    "refund " + id + ", " + refund.itemName() + ", " + refund.amount());
            outbox.add(shop, approve ? "REFUND_PAID" : "REFUND_REJECTED", refund, lead);
            return Optional.of(refund);
        });
    }

    List<Refund> all(String shop) {
        return db.in(shop, sql -> sql.sql(SELECT + "ORDER BY r.id DESC").param(shop).query(Refund.class).list());
    }

    List<Refund> of(String shop, String customer) {
        return db.in(shop, sql -> sql.sql(SELECT + "AND o.customer = ? ORDER BY r.id DESC")
                .params(shop, customer).query(Refund.class).list());
    }

    private Optional<Refund> ofItem(String shop, String itemId) {
        return db.in(shop, sql -> sql.sql(SELECT + "AND i.id = ?").params(shop, itemId)
                .query(Refund.class).optional());
    }
}
