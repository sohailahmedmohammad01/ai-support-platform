package dev.supportplatform.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import dev.supportplatform.simulator.Simulator;
import dev.supportplatform.simulator.Simulator.Mode;
import java.time.Duration;
import java.util.List;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.reactive.function.client.WebClient;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;
import reactor.core.publisher.Flux;

/** The whole gateway with real Redis and PostgreSQL. Needs Docker. */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
class GatewayTests {

    private static final long REAL_COST = Simulator.INPUT_TOKENS + 2L * Simulator.OUTPUT_TOKENS;
    private static final Simulator FIRST = new Simulator("first", Duration.ofMillis(10)).start("127.0.0.1", 0);
    private static final Simulator SECOND = new Simulator("second", Duration.ofMillis(10)).start("127.0.0.1", 0);

    /** As beans, so they stop after the gateway, which writes its last usage when it stops. */
    @TestConfiguration(proxyBeanMethods = false)
    static class Databases {
        @Bean @ServiceConnection(name = "redis")
        GenericContainer<?> redis() {
            return new GenericContainer<>("redis:8-alpine").withExposedPorts(6379);
        }

        @Bean @ServiceConnection
        PostgreSQLContainer postgres() {
            return new PostgreSQLContainer("postgres:18-alpine");
        }
    }

    @DynamicPropertySource
    static void settings(DynamicPropertyRegistry registry) {
        registry.add("gateway.secret", () -> "t".repeat(32));
        registry.add("management.server.port", () -> 0);
        registry.add("gateway.max-output-tokens", () -> 100);
        List.of(FIRST, SECOND).forEach(simulator -> {
            String name = "gateway.providers." + (simulator == FIRST ? "local" : "backup");
            registry.add(name + ".url", simulator::url);
            registry.add(name + ".input-price", () -> 1);
            registry.add(name + ".output-price", () -> 2);
            registry.add(name + ".first-word", () -> "500ms");
            registry.add(name + ".whole", () -> "500ms");
        });
        registry.add("gateway.shops.small.requests-per-minute", () -> 100_000);
        registry.add("gateway.shops.small.burst", () -> 1000);
        registry.add("gateway.shops.small.daily-budget", () -> 0.005);
    }

    @LocalServerPort int port;
    @Autowired ShopKeys keys;
    @Autowired JdbcTemplate db;
    @Autowired Limits limits;
    @Autowired UsageLog usage;
    @Autowired ReactiveStringRedisTemplate redis;
    @Autowired @Qualifier("redis") GenericContainer<?> redisServer;
    @Autowired PostgreSQLContainer postgres;

    @BeforeEach
    void clean() {
        FIRST.behave(Mode.OK);
        SECOND.behave(Mode.OK);
        usage.write();
        db.update("delete from usage");
        redis.execute(connection -> connection.serverCommands().flushAll()).blockLast();
    }

    @AfterAll
    static void stop() {
        FIRST.stop();
        SECOND.stop();
    }

    private ResponseEntity<String> ask(int port, String shop, String question, String more, String cache) {
        return WebClient.create("http://127.0.0.1:" + port).post().uri("/v1/chat/completions")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + keys.keyFor(shop))
                .headers(h -> { if (cache != null) h.set("X-Gateway-Cache", cache); })
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue("{\"model\":\"support\"," + more + "\"messages\":[{\"role\":\"user\",\"content\":\""
                        + question + "\"}]}")
                .exchangeToMono(answer -> answer.toEntity(String.class)).block(Duration.ofSeconds(20));
    }

    private static void eventually(BooleanSupplier check) throws InterruptedException {
        for (int i = 0; i < 100 && !check.getAsBoolean(); i++) Thread.sleep(50);
        assertThat(check.getAsBoolean()).isTrue();
    }

    @Test
    void answersRecordsAndChargesOnlyWhatWasUsed() throws Exception {
        ResponseEntity<String> answer = ask(port, "lamp-shop", "Hi", "", null);
        assertThat(answer.getStatusCode().value()).isEqualTo(200);
        assertThat(answer.getHeaders().getFirst("X-Gateway-Provider")).isEqualTo("local");
        assertThat(answer.getBody()).contains("You can return an item");
        eventually(() -> limits.spentToday("lamp-shop").block() == REAL_COST);
        eventually(() -> db.queryForObject("select count(*) from usage where shop = 'lamp-shop' and "
                + "provider = 'local' and outcome = 'ok' and cost_micros = " + REAL_COST, Integer.class) == 1);
    }

    @Test
    void streamsAndFallsBack() {
        FIRST.behave(Mode.ERROR);
        ResponseEntity<String> answer = ask(port, "lamp-shop", "Hi", "\"stream\":true,", null);
        assertThat(answer.getHeaders().getContentType().isCompatibleWith(MediaType.TEXT_EVENT_STREAM)).isTrue();
        assertThat(answer.getHeaders().getFirst("X-Gateway-Provider")).isEqualTo("backup");
        assertThat(answer.getBody()).contains("\"content\":\"You \"").endsWith("data: [DONE]\n\n")
                .doesNotContain("prompt_tokens");
    }

    @Test
    void aBrokenStreamEndsWithAnErrorAndNotAsIfItWereComplete() {
        FIRST.behave(Mode.BREAK);
        String body = ask(port, "lamp-shop", "Hi", "\"stream\":true,", null).getBody();
        assertThat(body).contains("\"content\":\"You \"").contains("broken_answer").doesNotContain("[DONE]");
    }

    @Test
    void aFailureCostsNothing() throws Exception {
        FIRST.behave(Mode.ERROR);
        SECOND.behave(Mode.ERROR);
        ResponseEntity<String> answer = ask(port, "lamp-shop", "Hi", "\"stream\":true,", null);
        assertThat(answer.getStatusCode().value()).isEqualTo(503);
        assertThat(answer.getBody()).contains("no_provider");
        eventually(() -> limits.spentToday("lamp-shop").block() == 0);
    }

    @Test
    void remembersGeneralAnswersForOneShopOnly() throws Exception {
        int before = FIRST.calls();
        ask(port, "lamp-shop", "Return policy?", "", "shared");
        eventually(() -> redis.keys("*:answer:*").count().block() == 1);
        assertThat(ask(port, "lamp-shop", "Return policy?", "", "shared").getHeaders().getFirst("X-Gateway-Cache"))
                .isEqualTo("hit");
        ResponseEntity<String> stream = ask(port, "lamp-shop", "Return policy?", "\"stream\":true,", "shared");
        assertThat(stream.getHeaders().getFirst("X-Gateway-Cache")).isEqualTo("hit");
        assertThat(stream.getBody()).contains("You can return an item within 30 days.").endsWith("[DONE]\n\n");
        assertThat(FIRST.calls()).isEqualTo(before + 1);
        assertThat(ask(port, "tea-shop", "Return policy?", "", "shared").getHeaders().getFirst("X-Gateway-Cache"))
                .isNull();
        assertThat(FIRST.calls()).isEqualTo(before + 2);
        eventually(() -> limits.spentToday("lamp-shop").block() == REAL_COST);
    }

    @Test
    void slowsDownAShopThatSendsTooMuch() {
        List<HttpStatusCode> answers = Flux.range(0, 15).map(i -> ask(port, "tea-shop", "Hi", "", null))
                .map(a -> (HttpStatusCode) a.getStatusCode()).collectList().block();
        assertThat(answers.stream().filter(s -> s.value() == 200).count()).isBetween(10L, 11L);
        assertThat(ask(port, "tea-shop", "Hi", "", null).getHeaders().getFirst(HttpHeaders.RETRY_AFTER)).isNotNull();
        assertThat(ask(port, "lamp-shop", "Hi", "", null).getStatusCode().value()).isEqualTo(200);
    }

    @Test
    void refusesAWrongKey() {
        int status = WebClient.create("http://127.0.0.1:" + port).post().uri("/v1/chat/completions")
                .header(HttpHeaders.AUTHORIZATION, "Bearer lamp-shop.wrong")
                .contentType(MediaType.APPLICATION_JSON).bodyValue("{}")
                .exchangeToMono(a -> a.toBodilessEntity()).block().getStatusCode().value();
        assertThat(status).isEqualTo(401);
    }

    /** 400 requests at once through two gateways, with money for about 130 of them. */
    @Test
    void twoCopiesTogetherNeverSpendMoreThanTheBudget() throws Exception {
        try (ConfigurableApplicationContext copy = new SpringApplicationBuilder(GatewayApplication.class).run(
                "--server.port=0", "--management.server.port=0", "--gateway.secret=" + "t".repeat(32),
                "--spring.data.redis.url=redis://" + redisServer.getHost() + ":" + redisServer.getMappedPort(6379),
                "--spring.datasource.url=" + postgres.getJdbcUrl(),
                "--spring.datasource.username=" + postgres.getUsername(),
                "--spring.datasource.password=" + postgres.getPassword(),
                "--gateway.max-output-tokens=100",
                "--gateway.providers.local.url=" + FIRST.url(), "--gateway.providers.backup.url=" + SECOND.url(),
                "--gateway.providers.local.input-price=1", "--gateway.providers.local.output-price=2",
                "--gateway.providers.backup.input-price=1", "--gateway.providers.backup.output-price=2",
                "--gateway.shops.small.requests-per-minute=100000", "--gateway.shops.small.burst=1000",
                "--gateway.shops.small.daily-budget=0.005")) {
            int other = Integer.parseInt(copy.getEnvironment().getProperty("local.server.port"));
            List<Integer> answers = Flux.range(0, 400)
                    .flatMap(i -> reactor.core.publisher.Mono.fromCallable(
                                    () -> ask(i % 2 == 0 ? port : other, "small", "Hi", "", null).getStatusCode().value())
                            .subscribeOn(reactor.core.scheduler.Schedulers.boundedElastic()), 60)
                    .collectList().block(Duration.ofSeconds(60));
            long ok = answers.stream().filter(s -> s == 200).count();
            assertThat(answers).containsOnly(200, 429);
            assertThat(ok).isBetween(20L, 5000 / REAL_COST);
            eventually(() -> limits.spentToday("small").block() == ok * REAL_COST);
            assertThat(ok * REAL_COST).isLessThanOrEqualTo(5000);
        }
    }
}
