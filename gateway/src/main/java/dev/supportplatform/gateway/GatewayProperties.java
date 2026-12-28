package dev.supportplatform.gateway;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * @param secret makes the shops' keys, see {@link ShopKeys}
 * @param routes a route name, used as the "model" in a request, and its providers in order of preference
 */
@Validated
@ConfigurationProperties("gateway")
record GatewayProperties(
        @NotBlank @Size(min = 32) String secret,
        @NotEmpty Map<String, @Valid Provider> providers,
        @NotEmpty Map<String, @NotEmpty List<String>> routes,
        @NotEmpty Map<String, @Valid Shop> shops,
        @Min(1) @DefaultValue("1024") int maxOutputTokens,
        @NotNull @DefaultValue("1h") Duration cacheFor) {

    /**
     * @param inputPrice US dollars for a million input tokens
     * @param firstWord how long to wait for the first word before trying the next provider
     * @param whole how long a complete answer may take
     */
    record Provider(
            @NotBlank String url,
            @NotBlank String model,
            @DefaultValue("") String apiKey,
            @PositiveOrZero double inputPrice,
            @PositiveOrZero double outputPrice,
            @NotNull @DefaultValue("10s") Duration firstWord,
            @NotNull @DefaultValue("60s") Duration whole) {}

    /** @param burst how many requests may arrive at once before the per-minute pace applies */
    record Shop(@Min(1) int requestsPerMinute, @Min(1) @DefaultValue("10") int burst,
            @PositiveOrZero double dailyBudget) {}

    GatewayProperties {
        for (var route : routes.entrySet()) {
            for (String name : route.getValue()) {
                if (!providers.containsKey(name)) {
                    throw new IllegalArgumentException(
                            "Route " + route.getKey() + " uses an unknown provider: " + name);
                }
            }
        }
    }
}
