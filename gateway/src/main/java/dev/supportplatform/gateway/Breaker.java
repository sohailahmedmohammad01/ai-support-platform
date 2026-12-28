package dev.supportplatform.gateway;

import java.time.Duration;
import java.util.function.LongSupplier;

/**
 * Stops sending requests to a provider that keeps failing, so customers don't wait for it each time.
 * After a pause, one request may try it again.
 */
final class Breaker {

    private final int failuresToOpen;
    private final long pauseNanos;
    private final LongSupplier clock;
    private int failures;
    private long openedAt;
    private boolean open;
    private boolean trying;

    Breaker(int failuresToOpen, Duration pause, LongSupplier clock) {
        this.failuresToOpen = failuresToOpen;
        this.pauseNanos = pause.toNanos();
        this.clock = clock;
    }

    /** True if the caller may use the provider now. It must then report how it went. */
    synchronized boolean allow() {
        if (!open) return true;
        if (trying || clock.getAsLong() - openedAt < pauseNanos) return false;
        trying = true;
        return true;
    }

    synchronized void succeeded() {
        failures = 0;
        open = false;
        trying = false;
    }

    synchronized void failed() {
        failures++;
        if (trying || failures >= failuresToOpen) {
            open = true;
            openedAt = clock.getAsLong();
        }
        trying = false;
    }

    /** The caller stopped before the provider could show whether it works. */
    synchronized void unknown() {
        trying = false;
    }

    synchronized boolean isOpen() {
        return open;
    }
}
