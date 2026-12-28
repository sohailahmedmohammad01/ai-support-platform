package dev.supportplatform.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import dev.supportplatform.gateway.GatewayProperties.Provider;
import dev.supportplatform.gateway.GatewayProperties.Shop;
import dev.supportplatform.simulator.Simulator;
import dev.supportplatform.simulator.Simulator.Mode;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.test.StepVerifier;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

class RouterTests {

    private static final Duration PATIENCE = Duration.ofMillis(400);

    private final JsonMapper json = JsonMapper.builder().build();
    private final Simulator first = new Simulator("first", Duration.ofMillis(20)).start("127.0.0.1", 0);
    private final Simulator second = new Simulator("second", Duration.ofMillis(20)).start("127.0.0.1", 0);
    private final Track track = new Track(100);
    private Router router;

    @BeforeEach
    void create() {
        router = new Router(new GatewayProperties("x".repeat(32),
                Map.of("first", provider(first), "second", provider(second)),
                Map.of("support", List.of("first", "second")),
                Map.of("shop", new Shop(60, 10, 1)), 100, Duration.ofHours(1)),
                WebClient.builder(), json, new SimpleMeterRegistry());
    }

    private static Provider provider(Simulator simulator) {
        return new Provider(simulator.url(), "m", "", 1, 2, PATIENCE, PATIENCE);
    }

    @AfterEach
    void stop() {
        first.stop();
        second.stop();
    }

    private ObjectNode request() {
        return (ObjectNode) json.readTree(
                "{\"model\":\"support\",\"max_tokens\":50,\"messages\":[{\"role\":\"user\",\"content\":\"Hi\"}]}");
    }

    private String text(ObjectNode piece) {
        return piece.path("choices").path(0).path("delta").path("content").asString("");
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void usesTheFirstProviderAndCountsItsTokens(boolean stream) {
        if (stream) {
            String answer = String.join("", router.pieces("support", request(), track)
                    .map(this::text).collectList().block());
            assertThat(answer).isEqualTo("You can return an item within 30 days.");
        } else {
            assertThat(router.whole("support", request(), track).block().path("choices").path(0)
                    .path("message").path("content").asString()).startsWith("You can return");
        }
        assertThat(track.provider).isEqualTo("first");
        assertThat(track.tries).isEqualTo(1);
        assertThat(track.cost()).isEqualTo(Simulator.INPUT_TOKENS + 2L * Simulator.OUTPUT_TOKENS);
        assertThat(second.calls()).isZero();
    }

    @ParameterizedTest
    @EnumSource(value = Mode.class, names = {"ERROR", "HANG"})
    void usesTheNextProviderWhenTheFirstFails(Mode mode) {
        first.behave(mode);
        assertThat(router.whole("support", request(), track).block().path("model").asString()).isEqualTo("second");
        assertThat(router.pieces("support", request(), new Track(100)).blockFirst().path("model").asString())
                .isEqualTo("second");
        assertThat(track.tries).isEqualTo(2);
    }

    @Test
    void neverMixesTwoProvidersInOneAnswer() {
        first.behave(Mode.BREAK);
        StepVerifier.create(router.pieces("support", request(), track).map(this::text).filter(t -> !t.isEmpty()))
                .expectNext("You ", "can ", "return ")
                .expectError(Router.BrokenAnswer.class)
                .verify(Duration.ofSeconds(5));
        assertThat(second.calls()).isZero();
        // Without the provider's own count, the budget is charged for the most it can have been.
        assertThat(track.inputTokens()).isEqualTo(100);
        assertThat(track.outputTokens()).isGreaterThan(3);
    }

    @Test
    void doesNotTryAWrongRequestAgain() {
        first.behave(Mode.REFUSE);
        StepVerifier.create(router.whole("support", request(), track))
                .expectErrorSatisfies(e -> assertThat(((GatewayException) e).status.value()).isEqualTo(400))
                .verify(Duration.ofSeconds(5));
        assertThat(second.calls()).isZero();
    }

    @Test
    void stopsAskingAProviderThatKeepsFailing() {
        first.behave(Mode.ERROR);
        for (int i = 0; i < 20; i++) router.whole("support", request(), new Track(100)).block();
        assertThat(first.calls()).isEqualTo(5);
        assertThat(second.calls()).isEqualTo(20);
    }

    @Test
    void saysSoWhenNobodyCanAnswer() {
        first.behave(Mode.ERROR);
        second.behave(Mode.ERROR);
        StepVerifier.create(router.pieces("support", request(), track))
                .expectErrorSatisfies(e -> assertThat(((GatewayException) e).code).isEqualTo("no_provider"))
                .verify(Duration.ofSeconds(5));
        assertThat(track.cost()).isZero();
    }
}
