package dev.supportplatform.orders;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import org.springframework.stereotype.Component;

/** Records what the agent and the support lead did. */
@Component
class ActivityLog {

    private final ShopDb db;
    private final Clock clock;

    ActivityLog(ShopDb db, Clock clock) {
        this.db = db;
        this.clock = clock;
    }

    record Entry(LocalDateTime at, String who, String action, String detail) {}

    void add(String shop, String who, String action, String detail) {
        db.in(shop, sql -> sql.sql("INSERT INTO activity (shop, at, who, action, detail) VALUES (?, ?, ?, ?, ?)")
                .params(shop, LocalDateTime.now(clock), who, action,
                        detail.length() <= 500 ? detail : detail.substring(0, 500))
                .update());
    }

    List<Entry> latest(String shop) {
        return db.in(shop, sql -> sql.sql(
                "SELECT at, who, action, detail FROM activity WHERE shop = ? ORDER BY id DESC LIMIT 50")
                .param(shop).query(Entry.class).list());
    }
}
