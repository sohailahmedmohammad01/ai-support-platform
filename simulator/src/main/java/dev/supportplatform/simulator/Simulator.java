package dev.supportplatform.simulator;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.netty.DisposableServer;
import reactor.netty.http.server.HttpServer;
import reactor.netty.http.server.HttpServerRequest;
import reactor.netty.http.server.HttpServerResponse;
import reactor.netty.resources.LoopResources;

/**
 * A stand-in for an AI provider that speaks the same format, and that tests can slow down or break.
 *
 * <p>Change how it behaves while it runs: {@code POST /behaviour?mode=ok|error|hang|break|refuse&firstMs=200}.
 */
public final class Simulator {

    /** ok answers, error returns 503, hang never answers, break stops halfway, refuse returns 400. */
    public enum Mode { OK, ERROR, HANG, BREAK, REFUSE }

    private static final List<String> WORDS =
            List.of("You ", "can ", "return ", "an ", "item ", "within ", "30 ", "days", ".");
    public static final int INPUT_TOKENS = 20;
    public static final int OUTPUT_TOKENS = WORDS.size();

    private final String name;
    private final AtomicInteger calls = new AtomicInteger();
    private volatile Mode mode = Mode.OK;
    private volatile Duration first;
    /** Its own threads, so stopping a gateway in the same process doesn't stop it too. */
    private final LoopResources threads = LoopResources.create("simulator");
    private DisposableServer server;

    public Simulator(String name, Duration first) {
        this.name = name;
        this.first = first;
    }

    public static void main(String[] args) {
        Simulator simulator = new Simulator(
                System.getenv().getOrDefault("NAME", "simulated"),
                Duration.ofMillis(Long.parseLong(System.getenv().getOrDefault("FIRST_MS", "200"))));
        simulator.start("0.0.0.0", Integer.parseInt(System.getenv().getOrDefault("PORT", "9100")));
        simulator.server.onDispose().block();
    }

    public Simulator start(String host, int port) {
        server = HttpServer.create().runOn(threads).host(host).port(port)
                .route(routes -> routes
                        .get("/health", (request, response) -> response.sendString(Mono.just("ok")))
                        .post("/behaviour", this::change)
                        .post("/v1/chat/completions", this::answer))
                .bindNow();
        return this;
    }

    public String url() {
        return "http://127.0.0.1:" + server.port() + "/v1";
    }

    public void stop() {
        server.disposeNow();
        threads.dispose();
    }

    public Simulator behave(Mode mode) {
        this.mode = mode;
        return this;
    }

    public int calls() {
        return calls.get();
    }

    private Mono<Void> change(HttpServerRequest request, HttpServerResponse response) {
        String query = request.uri().contains("?") ? request.uri().split("\\?", 2)[1] : "";
        for (String pair : query.split("&")) {
            String[] parts = pair.split("=", 2);
            if (parts[0].equals("mode")) mode = Mode.valueOf(parts[1].toUpperCase());
            if (parts[0].equals("firstMs")) first = Duration.ofMillis(Long.parseLong(parts[1]));
        }
        return response.sendString(Mono.just(name + " " + mode + " " + first.toMillis() + " ms\n")).then();
    }

    private Mono<Void> answer(HttpServerRequest request, HttpServerResponse response) {
        calls.incrementAndGet();
        return request.receive().aggregate().asString().defaultIfEmpty("").flatMap(body -> switch (mode) {
            case ERROR -> response.status(503).sendString(Mono.just("{}")).then();
            case REFUSE -> response.status(400)
                    .sendString(Mono.just("{\"error\":{\"message\":\"bad request\"}}")).then();
            case HANG -> Mono.never();
            default -> body.replace(" ", "").contains("\"stream\":true") ? stream(response) : whole(response);
        });
    }

    private Mono<Void> whole(HttpServerResponse response) {
        String text = mode == Mode.BREAK ? "" : """
                {"id":"sim","object":"chat.completion","created":0,"model":"%s","choices":[{"index":0,\
                "message":{"role":"assistant","content":"%s"},"finish_reason":"stop"}],%s}"""
                .formatted(name, String.join("", WORDS), usage());
        return response.header("Content-Type", "application/json")
                .sendString(Mono.delay(first).map(tick -> text)).then();
    }

    private Mono<Void> stream(HttpServerResponse response) {
        // Like real providers: a first chunk with no words, then the words, then the token counts.
        Flux<String> start = Flux.just(chunk("{\"role\":\"assistant\",\"content\":\"\"}", "null"));
        Flux<String> words = Flux.fromStream(() -> IntStream.range(0, WORDS.size())
                        .mapToObj(i -> chunk("{\"content\":\"" + WORDS.get(i) + "\"}", "null")))
                .delayElements(Duration.ofMillis(5)).delaySubscription(first);
        Flux<String> end = Flux.just(
                chunk("{}", "\"stop\""),
                "{\"id\":\"sim\",\"object\":\"chat.completion.chunk\",\"created\":0,\"model\":\"" + name
                        + "\",\"choices\":[]," + usage() + "}",
                "[DONE]");
        Flux<String> all = mode == Mode.BREAK
                ? start.concatWith(words.take(3)).concatWith(Mono.error(new IllegalStateException("broken")))
                : start.concatWith(words).concatWith(end);
        return response.sse()
                .sendString(all.map(data -> "data: " + data + "\n\n")).then();
    }

    private String chunk(String delta, String finish) {
        return "{\"id\":\"sim\",\"object\":\"chat.completion.chunk\",\"created\":0,\"model\":\"" + name
                + "\",\"choices\":[{\"index\":0,\"delta\":" + delta + ",\"finish_reason\":" + finish + "}]}";
    }

    private static String usage() {
        return "\"usage\":{\"prompt_tokens\":" + INPUT_TOKENS + ",\"completion_tokens\":" + OUTPUT_TOKENS
                + ",\"total_tokens\":" + (INPUT_TOKENS + OUTPUT_TOKENS) + "}";
    }
}
