package dev.supportplatform.gateway;

import dev.supportplatform.gateway.Limits.Reservation;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.publisher.SignalType;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** The same address and format as OpenAI's chat API, so existing AI libraries work unchanged. */
@RestController
class ChatController {

    private final GatewayProperties properties;
    private final ShopKeys keys;
    private final Limits limits;
    private final AnswerCache cache;
    private final Router router;
    private final UsageLog usage;
    private final JsonMapper json;

    ChatController(GatewayProperties properties, ShopKeys keys, Limits limits, AnswerCache cache,
            Router router, UsageLog usage, JsonMapper json) {
        this.properties = properties;
        this.keys = keys;
        this.limits = limits;
        this.cache = cache;
        this.router = router;
        this.usage = usage;
        this.json = json;
    }

    @GetMapping("/v1/budget")
    Mono<Map<String, Object>> budget(
            @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
        String shop = keys.shop(authorization);
        return limits.spentToday(shop).map(spent -> Map.of("shop", shop, "spentToday", spent / 1e6,
                "dailyBudget", properties.shops().get(shop).dailyBudget()));
    }

    @PostMapping("/v1/chat/completions")
    Mono<Void> chat(
            @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(name = "X-Gateway-Cache", required = false) String cacheWish,
            @RequestBody JsonNode body, ServerHttpResponse response) {
        String shop = keys.shop(authorization);
        ObjectNode request = ChatRequest.check(body, properties);
        String route = request.path("model").asString();
        boolean stream = request.path("stream").asBoolean(false);
        boolean wantsUsage = request.path("stream_options").path("include_usage").asBoolean(false);
        int bytes = json.writeValueAsBytes(request).length;
        Track track = new Track(bytes);
        String key = AnswerCache.mayRemember(cacheWish, request) ? cache.key(shop, request) : null;

        Mono<JsonNode> remembered = key == null ? Mono.empty() : cache.find(key);
        return remembered.map(java.util.Optional::of).defaultIfEmpty(java.util.Optional.empty())
                .flatMap(found -> {
                    if (found.isPresent()) {
                        // Free, but still counts towards the pace.
                        return limits.admit(shop, 0).flatMap(admitted -> {
                            record(shop, route, track, "cached");
                            response.getHeaders().set("X-Gateway-Cache", "hit");
                            return stream
                                    ? writePieces(response, Answers.asPieces((ObjectNode) found.get()), wantsUsage)
                                    : writeWhole(response, found.get());
                        });
                    }
                    long atMost = Cost.atMost(router.providers(route), bytes, request.path("max_tokens").asInt());
                    return limits.admit(shop, atMost).flatMap(reservation -> stream
                            ? streamed(shop, route, request, key, wantsUsage, track, reservation, response)
                            : whole(shop, route, request, key, track, reservation, response));
                });
    }

    private Mono<Void> whole(String shop, String route, ObjectNode request, String key, Track track,
            Reservation reservation, ServerHttpResponse response) {
        return router.whole(route, request, track)
                .doOnNext(answer -> {
                    if (key != null && Answers.isComplete(answer)) cache.remember(key, answer);
                    name(response, track);
                })
                .doOnError(e -> finish(shop, route, track, reservation, SignalType.ON_ERROR))
                .doOnSuccess(answer -> finish(shop, route, track, reservation, SignalType.ON_COMPLETE))
                .doOnCancel(() -> finish(shop, route, track, reservation, SignalType.CANCEL))
                .flatMap(answer -> writeWhole(response, answer));
    }

    private Mono<Void> streamed(String shop, String route, ObjectNode request, String key, boolean wantsUsage,
            Track track, Reservation reservation, ServerHttpResponse response) {
        Answers.Collector collector = new Answers.Collector(json);
        Flux<ObjectNode> pieces = router.pieces(route, request, track)
                .doOnNext(piece -> {
                    name(response, track);
                    if (key != null) collector.add(piece);
                })
                .doOnComplete(() -> {
                    if (key != null) collector.answer().ifPresent(answer -> cache.remember(key, answer));
                })
                .doFinally(signal -> finish(shop, route, track, reservation, signal));
        return writePieces(response, pieces, wantsUsage);
    }

    private void finish(String shop, String route, Track track, Reservation reservation, SignalType signal) {
        reservation.settle(track.cost());
        record(shop, route, track, switch (signal) {
            case ON_COMPLETE -> "ok";
            case CANCEL -> "stopped";
            default -> track.provider == null ? "failed" : "broken";
        });
    }

    private void record(String shop, String route, Track track, String outcome) {
        usage.add(new Usage(Instant.now(), shop, route, track.provider, outcome, track.tries,
                track.inputTokens(), track.outputTokens(), track.cost(), track.firstMs, track.elapsedMs()));
    }

    /** Before the first byte is written, so headers can still change. */
    private static void name(ServerHttpResponse response, Track track) {
        if (response.isCommitted()) return;
        response.getHeaders().set("X-Gateway-Provider", track.provider);
        response.getHeaders().set("X-Gateway-Tries", String.valueOf(track.tries));
    }

    private Mono<Void> writeWhole(ServerHttpResponse response, JsonNode answer) {
        response.getHeaders().setContentType(MediaType.APPLICATION_JSON);
        return response.writeWith(Mono.just(buffer(response, json.writeValueAsString(answer))));
    }

    private Mono<Void> writePieces(ServerHttpResponse response, Flux<ObjectNode> pieces, boolean wantsUsage) {
        AtomicBoolean sent = new AtomicBoolean();
        Flux<String> events = pieces
                .filter(piece -> wantsUsage || !piece.path("choices").isEmpty())
                .map(json::writeValueAsString)
                .concatWith(Mono.just("[DONE]"))
                .doOnNext(event -> sent.set(true))
                // Nothing sent yet: a normal error. Otherwise the status is gone, so the stream says it.
                .onErrorResume(e -> sent.get()
                        ? Mono.just(json.writeValueAsString(Errors.body("broken_answer", e.getMessage())))
                        : Mono.error(e));
        return response.writeAndFlushWith(events.map(event -> {
            if (!response.isCommitted()) {
                response.getHeaders().setContentType(MediaType.TEXT_EVENT_STREAM);
                response.getHeaders().setCacheControl("no-store");
            }
            return Mono.just(buffer(response, "data: " + event + "\n\n"));
        }));
    }

    private static DataBuffer buffer(ServerHttpResponse response, String text) {
        return response.bufferFactory().wrap(text.getBytes(StandardCharsets.UTF_8));
    }
}
