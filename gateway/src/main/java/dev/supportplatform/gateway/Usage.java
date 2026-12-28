package dev.supportplatform.gateway;

import java.time.Instant;

/** What one request used. The outcome is ok, cached, stopped (by the caller), broken or failed. */
record Usage(Instant at, String shop, String route, String provider, String outcome, int tries,
        long inputTokens, long outputTokens, long costMicros, Long firstMs, long totalMs) {}
