package dev.supportplatform.audit;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/** The part of the order service's event that is recorded here. */
record RefundEvent(UUID eventId, String type, String shop, long refundId, String itemName, String reason,
        BigDecimal amount, String by, Instant at) {

    RefundEvent {
        if (eventId == null || type == null || shop == null || itemName == null || reason == null
                || amount == null || by == null || at == null) {
            throw new IllegalArgumentException("The event has missing fields");
        }
    }
}
