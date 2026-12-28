package dev.supportplatform.gateway;

import dev.supportplatform.gateway.GatewayProperties.Shop;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

/**
 * Each shop's pace and daily budget, shared by all copies of the gateway through Redis.
 *
 * <p>The most a request can cost is set aside before it starts, and what it didn't use is given back
 * afterwards. If a gateway stops halfway, the money stays set aside: the shop may get less that day,
 * but never spends more.
 */
@Component
class Limits {

    private static final Logger log = LoggerFactory.getLogger(Limits.class);
    private static final Duration PATIENCE = Duration.ofSeconds(2);
    @SuppressWarnings("rawtypes")
    private static final RedisScript<List> ADMIT =
            RedisScript.of(new ClassPathResource("scripts/admit.lua"), List.class);

    private final ReactiveStringRedisTemplate redis;
    private final GatewayProperties properties;

    Limits(ReactiveStringRedisTemplate redis, GatewayProperties properties) {
        this.redis = redis;
        this.properties = properties;
    }

    Mono<Reservation> admit(String shop, long atMost) {
        Shop limits = properties.shops().get(shop);
        String spentKey = "{" + shop + "}:spent:" + LocalDate.now(Clock.systemUTC());
        return redis.execute(ADMIT, List.of("{" + shop + "}:pace", spentKey), List.of(
                        String.valueOf(limits.requestsPerMinute()), String.valueOf(limits.burst()),
                        String.valueOf(atMost), String.valueOf(Cost.fromDollars(limits.dailyBudget()))))
                .next()
                .timeout(PATIENCE)
                // Without Redis there is no way to know what a shop has spent, so the answer is no.
                .onErrorMap(e -> {
                    log.error("Can't check limits: {}", e.toString());
                    return new GatewayException(HttpStatus.SERVICE_UNAVAILABLE, "limits_unavailable",
                            "Can't check this shop's limits right now.", 1);
                })
                .map(reply -> {
                    long result = (Long) reply.get(0);
                    long detail = (Long) reply.get(1);
                    if (result == 1) {
                        throw new GatewayException(HttpStatus.TOO_MANY_REQUESTS, "rate_limit_exceeded",
                                "Too many requests for this shop.", (detail + 999) / 1000);
                    }
                    if (result == 2) {
                        throw new GatewayException(HttpStatus.TOO_MANY_REQUESTS, "insufficient_quota",
                                "This shop's budget for today can't cover this request.");
                    }
                    return new Reservation(spentKey, atMost);
                });
    }

    Mono<Long> spentToday(String shop) {
        return redis.opsForValue().get("{" + shop + "}:spent:" + LocalDate.now(Clock.systemUTC()))
                .map(Long::valueOf).defaultIfEmpty(0L);
    }

    final class Reservation {

        private final String key;
        private final long amount;
        private final AtomicBoolean settled = new AtomicBoolean();

        private Reservation(String key, long amount) {
            this.key = key;
            this.amount = amount;
        }

        long amount() {
            return amount;
        }

        /** Gives back what the request didn't use. Only the first call counts. */
        void settle(long cost) {
            if (cost >= amount || !settled.compareAndSet(false, true)) return;
            redis.opsForValue().decrement(key, amount - cost).timeout(PATIENCE)
                    .subscribe(left -> {}, e -> log.warn("Couldn't return unused budget: {}", e.toString()));
        }
    }
}
