package dev.supportplatform.orders;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/** Saves refund events next to the refunds. OutboxRelay sends them to Kafka afterwards. */
@Component
class Outbox {

    /** Without the customer's own words, because other services don't need them. */
    record RefundEvent(UUID eventId, String type, String shop, long refundId, String itemName, Reason reason,
            BigDecimal amount, String by, Instant at) {}

    private final ShopDb db;
    private final JsonMapper json;
    private final Clock clock;

    Outbox(ShopDb db, JsonMapper json, Clock clock) {
        this.db = db;
        this.json = json;
        this.clock = clock;
    }

    /** Joins the caller's transaction, so the refund and its event are saved together or not at all. */
    void add(String shop, String type, RefundService.Refund refund, String by) {
        String event = json.writeValueAsString(new RefundEvent(UUID.randomUUID(), type, shop, refund.id(),
                refund.itemName(), refund.reason(), refund.amount(), by, clock.instant()));
        db.in(shop, sql -> sql.sql("INSERT INTO outbox (shop, refund_id, event) VALUES (?, ?, ?)")
                .params(shop, refund.id(), event).update());
    }
}
