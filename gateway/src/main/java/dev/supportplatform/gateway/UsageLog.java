package dev.supportplatform.gateway;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PreDestroy;
import java.sql.Timestamp;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Writes usage to PostgreSQL in groups, away from the requests, so a slow database can't slow down
 * an answer. The budget doesn't depend on it: that lives in Redis.
 */
@Component
class UsageLog {

    private static final Logger log = LoggerFactory.getLogger(UsageLog.class);
    private static final int GROUP = 500;

    private final BlockingQueue<Usage> waiting = new LinkedBlockingQueue<>(50_000);
    private final JdbcTemplate db;
    private final TransactionTemplate together;
    private final MeterRegistry metrics;
    private final Counter dropped;

    UsageLog(JdbcTemplate db, TransactionTemplate together, MeterRegistry metrics) {
        this.db = db;
        this.together = together;
        this.metrics = metrics;
        this.dropped = metrics.counter("gateway.usage.dropped");
        metrics.gauge("gateway.usage.waiting", waiting, BlockingQueue::size);
    }

    void add(Usage usage) {
        String provider = usage.provider() == null ? "none" : usage.provider();
        metrics.counter("gateway.requests", "shop", usage.shop(), "provider", provider,
                "outcome", usage.outcome()).increment();
        metrics.counter("gateway.cost.dollars", "shop", usage.shop(), "provider", provider)
                .increment(usage.costMicros() / 1e6);
        metrics.timer("gateway.answer", "provider", provider, "outcome", usage.outcome())
                .record(Duration.ofMillis(usage.totalMs()));
        if (!waiting.offer(usage)) dropped.increment();
    }

    @Scheduled(fixedDelay = 500)
    synchronized void write() {
        List<Usage> group = new ArrayList<>(GROUP);
        while (waiting.drainTo(group, GROUP) > 0) {
            try {
                // All or nothing, so trying again can't count a request twice.
                together.executeWithoutResult(status -> db.batchUpdate("""
                        insert into usage (at, shop, route, provider, outcome, tries, input_tokens,
                          output_tokens, cost_micros, first_ms, total_ms)
                        values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""", group, GROUP, (row, u) -> {
                    row.setTimestamp(1, Timestamp.from(u.at()));
                    row.setString(2, u.shop());
                    row.setString(3, u.route());
                    row.setString(4, u.provider());
                    row.setString(5, u.outcome());
                    row.setInt(6, u.tries());
                    row.setLong(7, u.inputTokens());
                    row.setLong(8, u.outputTokens());
                    row.setLong(9, u.costMicros());
                    row.setObject(10, u.firstMs());
                    row.setLong(11, u.totalMs());
                }));
            } catch (RuntimeException e) {
                log.warn("Couldn't write usage, will try again: {}", e.toString());
                int kept = 0;
                for (Usage usage : group) if (waiting.offer(usage)) kept++;
                dropped.increment(group.size() - kept);
                return;
            }
            group.clear();
        }
    }

    @PreDestroy
    void writeTheRest() {
        write();
    }
}
