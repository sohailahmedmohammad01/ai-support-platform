package dev.supportplatform.gateway;

import dev.supportplatform.gateway.GatewayProperties.Provider;
import java.util.Collection;

/** Money in millionths of a dollar, as whole numbers, so adding many small amounts stays exact. */
final class Cost {

    /** Room for the text a provider wraps around the messages before counting tokens. */
    private static final int WRAPPING = 512;

    private Cost() {}

    static long of(Provider provider, long inputTokens, long outputTokens) {
        return (long) Math.ceil(inputTokens * provider.inputPrice() + outputTokens * provider.outputPrice());
    }

    /**
     * The most a request can cost. A token is at least one byte of text, so the size of the request
     * can't be lower than its number of tokens. Any provider in the route may end up answering.
     */
    static long atMost(Collection<Provider> route, int requestBytes, int maxOutputTokens) {
        return route.stream()
                .mapToLong(p -> of(p, (long) requestBytes + WRAPPING, maxOutputTokens))
                .max().orElse(0);
    }

    static long fromDollars(double dollars) {
        return Math.round(dollars * 1_000_000);
    }
}
