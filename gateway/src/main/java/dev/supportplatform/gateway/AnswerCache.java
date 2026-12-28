package dev.supportplatform.gateway;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Remembers answers to general questions, for one shop at a time.
 *
 * <p>The caller must ask for it, because only the caller knows whether an answer is personal.
 * Requests with tools are never remembered: tools read a customer's own data.
 */
@Component
class AnswerCache {

    private static final Logger log = LoggerFactory.getLogger(AnswerCache.class);
    private static final Duration PATIENCE = Duration.ofMillis(300);

    private final ReactiveStringRedisTemplate redis;
    private final JsonMapper json;
    private final Duration keep;

    AnswerCache(ReactiveStringRedisTemplate redis, JsonMapper json, GatewayProperties properties) {
        this.redis = redis;
        this.json = json;
        this.keep = properties.cacheFor();
    }

    static boolean mayRemember(String wish, ObjectNode request) {
        if (!"shared".equals(wish) || request.has("tools")) return false;
        for (JsonNode message : request.path("messages")) {
            if (message.path("role").asString("").equals("tool")) return false;
        }
        return true;
    }

    /** Everything that can change the answer is part of the key. How it is sent back is not. */
    String key(String shop, ObjectNode request) {
        ObjectNode same = request.deepCopy();
        same.remove("stream");
        same.remove("stream_options");
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256")
                    .digest(json.writeValueAsString(same).getBytes(StandardCharsets.UTF_8));
            return "{" + shop + "}:answer:" + HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** A cache that doesn't work must not stop an answer, so problems count as "not found". */
    Mono<JsonNode> find(String key) {
        return redis.opsForValue().get(key).timeout(PATIENCE).map(json::readTree).onErrorResume(e -> {
            log.warn("Couldn't read the cache: {}", e.toString());
            return Mono.empty();
        });
    }

    void remember(String key, JsonNode answer) {
        redis.opsForValue().set(key, json.writeValueAsString(answer), keep).timeout(PATIENCE)
                .subscribe(done -> {}, e -> log.warn("Couldn't write the cache: {}", e.toString()));
    }
}
