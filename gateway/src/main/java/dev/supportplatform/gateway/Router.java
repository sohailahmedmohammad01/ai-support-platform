package dev.supportplatform.gateway;

import dev.supportplatform.gateway.GatewayProperties.Provider;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.client.reactive.ReactorClientHttpConnector;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.client.WebClientResponseException;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.netty.http.client.HttpClient;
import reactor.netty.resources.ConnectionProvider;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Sends a request to the first provider of a route that works.
 *
 * <p>The next provider gets its turn only while the caller hasn't seen anything yet. After that, a
 * different model would continue somebody else's sentence, so the answer ends with an error instead.
 */
@Component
class Router {

    private static final Logger log = LoggerFactory.getLogger(Router.class);
    private static final ParameterizedTypeReference<ServerSentEvent<String>> EVENT =
            new ParameterizedTypeReference<>() {};
    /** The request itself is wrong, so another provider would refuse it too. */
    private static final Set<Integer> CALLERS_FAULT = Set.of(400, 413, 422);

    /** The answer stopped after the caller had already seen part of it. */
    static final class BrokenAnswer extends RuntimeException {
        BrokenAnswer() {
            super("The answer stopped halfway.", null, false, false);
        }
    }

    private record Target(String name, Provider provider, WebClient client, Breaker breaker) {}

    private final Map<String, Target> targets = new LinkedHashMap<>();
    private final GatewayProperties properties;
    private final JsonMapper json;

    Router(GatewayProperties properties, WebClient.Builder builder, JsonMapper json, MeterRegistry metrics) {
        this.properties = properties;
        this.json = json;
        properties.providers().forEach((name, provider) -> {
            // Its own connections, so one slow provider can't use up everybody's.
            HttpClient http = HttpClient.create(ConnectionProvider.builder(name).maxConnections(1000)
                            .pendingAcquireTimeout(Duration.ofSeconds(2)).build())
                    .option(io.netty.channel.ChannelOption.CONNECT_TIMEOUT_MILLIS, 2000);
            WebClient client = builder.clone().baseUrl(provider.url())
                    .clientConnector(new ReactorClientHttpConnector(http))
                    .defaultHeaders(h -> {
                        if (!provider.apiKey().isBlank()) h.setBearerAuth(provider.apiKey());
                    })
                    .build();
            Breaker breaker = new Breaker(5, Duration.ofSeconds(10), System::nanoTime);
            targets.put(name, new Target(name, provider, client, breaker));
            Gauge.builder("gateway.breaker.open", breaker, b -> b.isOpen() ? 1 : 0)
                    .tag("provider", name).register(metrics);
        });
    }

    List<Provider> providers(String route) {
        return properties.routes().get(route).stream().map(properties.providers()::get).toList();
    }

    /** The complete answer at once. */
    Mono<ObjectNode> whole(String route, ObjectNode request, Track track) {
        return attempt(route, 0, track, target -> target.client().post().uri("/chat/completions")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(body(request, target, false))
                .retrieve().bodyToMono(String.class)
                .map(this::parse)
                .filter(answer -> answer.path("choices").path(0).path("message").isObject())
                .switchIfEmpty(Mono.error(() -> new IllegalStateException("empty answer")))
                .timeout(target.provider().whole())
                .flux()).next();
    }

    /** The answer in pieces, as the provider writes it. */
    Flux<ObjectNode> pieces(String route, ObjectNode request, Track track) {
        return attempt(route, 0, track, target -> {
            AtomicBoolean finished = new AtomicBoolean();
            Flux<ObjectNode> pieces = target.client().post().uri("/chat/completions")
                    .contentType(MediaType.APPLICATION_JSON)
                    .header(HttpHeaders.ACCEPT, MediaType.TEXT_EVENT_STREAM_VALUE)
                    .bodyValue(body(request, target, true))
                    .retrieve().bodyToFlux(EVENT)
                    .mapNotNull(ServerSentEvent::data)
                    .takeUntil(data -> {
                        if (data.equals("[DONE]")) finished.set(true);
                        return finished.get();
                    })
                    .filter(data -> !data.equals("[DONE]"))
                    .map(this::parse)
                    // A connection that just closes looks like a normal end, but isn't one.
                    .concatWith(Mono.defer(() -> finished.get() ? Mono.empty()
                            : Mono.error(new IllegalStateException("closed too early"))));
            Duration patience = target.provider().firstWord();
            return fromFirstWord(pieces).timeout(Mono.delay(patience), piece -> Mono.delay(patience));
        });
    }

    private Flux<ObjectNode> attempt(String route, int from, Track track, Function<Target, Flux<ObjectNode>> call) {
        List<String> names = properties.routes().get(route);
        for (int i = from; i < names.size(); i++) {
            Target target = targets.get(names.get(i));
            if (!target.breaker().allow()) continue;
            int next = i + 1;
            AtomicBoolean shown = new AtomicBoolean();
            track.tries++;
            return call.apply(target)
                    .doOnNext(piece -> {
                        shown.set(true);
                        track.answering(target.name(), target.provider());
                        track.saw(piece, json.writeValueAsString(piece.path("choices"))
                                .getBytes(StandardCharsets.UTF_8).length);
                    })
                    .doOnComplete(target.breaker()::succeeded)
                    .doOnCancel(target.breaker()::unknown)
                    .onErrorResume(e -> {
                        if (e instanceof WebClientResponseException answer
                                && CALLERS_FAULT.contains(answer.getStatusCode().value())) {
                            target.breaker().succeeded();
                            return Flux.error(new GatewayException(answer.getStatusCode(),
                                    "invalid_request_error", "The provider refused this request."));
                        }
                        target.breaker().failed();
                        log.warn("Provider {} failed: {}", target.name(), e.toString());
                        return shown.get() ? Flux.error(new BrokenAnswer()) : attempt(route, next, track, call);
                    });
        }
        return Flux.error(new GatewayException(HttpStatus.SERVICE_UNAVAILABLE, "no_provider",
                "No AI provider can answer right now.", 5));
    }

    /**
     * Holds back the empty pieces that providers send first. Otherwise "I'm starting" would count as
     * part of the answer, and it would be too late to use another provider.
     */
    private static Flux<ObjectNode> fromFirstWord(Flux<ObjectNode> pieces) {
        return Flux.defer(() -> {
            List<ObjectNode> held = new ArrayList<>();
            AtomicBoolean started = new AtomicBoolean();
            return pieces.concatMapIterable(piece -> {
                if (started.get()) return List.of(piece);
                held.add(piece);
                JsonNode choice = piece.path("choices").path(0);
                JsonNode delta = choice.path("delta");
                if (delta.path("content").asString("").isEmpty() && !delta.path("tool_calls").isArray()
                        && !choice.path("finish_reason").isString()) return List.<ObjectNode>of();
                started.set(true);
                return held;
            });
        });
    }

    private ObjectNode parse(String text) {
        if (json.readTree(text) instanceof ObjectNode answer && !answer.has("error")) return answer;
        throw new IllegalStateException("the provider sent an error");
    }

    private static ObjectNode body(ObjectNode request, Target target, boolean stream) {
        ObjectNode body = request.deepCopy();
        body.put("model", target.provider().model());
        body.put("stream", stream);
        if (stream) body.putObject("stream_options").put("include_usage", true);
        else body.remove("stream_options");
        return body;
    }
}
