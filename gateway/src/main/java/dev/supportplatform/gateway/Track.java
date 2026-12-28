package dev.supportplatform.gateway;

import dev.supportplatform.gateway.GatewayProperties.Provider;
import java.util.concurrent.TimeUnit;
import tools.jackson.databind.JsonNode;

/** Follows one request: who answers, how fast, and how many tokens it uses. */
final class Track {

    private final long started = System.nanoTime();
    private final int requestBytes;
    int tries;
    String provider;
    Long firstMs;
    private Provider answeredBy;
    private JsonNode usage;
    private long textBytes;

    Track(int requestBytes) {
        this.requestBytes = requestBytes;
    }

    void answering(String name, Provider by) {
        if (firstMs == null) firstMs = elapsedMs();
        provider = name;
        answeredBy = by;
    }

    void saw(JsonNode answer, int bytes) {
        if (answer.path("usage").isObject()) usage = answer.path("usage");
        textBytes += bytes;
    }

    long inputTokens() {
        if (answeredBy == null) return 0;
        // Without the provider's own count, use the most it can be, so a shop's budget stays safe.
        return usage != null ? usage.path("prompt_tokens").asLong(0) : requestBytes;
    }

    long outputTokens() {
        if (answeredBy == null) return 0;
        return usage != null ? usage.path("completion_tokens").asLong(0) : textBytes;
    }

    long cost() {
        return answeredBy == null ? 0 : Cost.of(answeredBy, inputTokens(), outputTokens());
    }

    long elapsedMs() {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
    }
}
