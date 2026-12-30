package dev.supportplatform.audit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.CannotCreateTransactionException;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** Sends events through a real Kafka. Each test uses its own shop, so they don't disturb each other. */
@SpringBootTest(properties = {"audit.jwt-secret=" + AuditTests.SECRET,
        "spring.datasource.hikari.connection-timeout=1000"})
@Import(AuditTests.Containers.class)
@AutoConfigureMockMvc
class AuditTests {

    static final String SECRET = "a-test-secret-with-at-least-32-characters";

    @TestConfiguration(proxyBeanMethods = false)
    static class Containers {
        @Bean @ServiceConnection
        KafkaContainer kafka() {
            return new KafkaContainer("apache/kafka:4.4.0");
        }

        @Bean @ServiceConnection
        PostgreSQLContainer postgres() {
            return new PostgreSQLContainer("postgres:18-alpine");
        }
    }

    @Autowired KafkaTemplate<Object, Object> sender;
    @Autowired AuditStore store;
    @Autowired JdbcClient app;
    @Autowired MockMvc mvc;
    @Autowired KafkaContainer kafka;
    @Autowired PostgreSQLContainer postgres;

    @Test
    void anEventThatArrivesTwiceIsRecordedOnce() {
        String event = event("twice", "REFUND_PAID", 1);
        send("twice", event);
        send("twice", event);
        send("twice", event("twice", "REFUND_REJECTED", 2));
        waitFor("twice", 2);
        assertThat(store.totals("twice").paid()).isEqualTo(1);
        assertThat(store.totals("twice").paidAmount()).isEqualByComparingTo("91.50");
    }

    @Test
    void aBrokenEventIsSetAsideAndTheNextOneStillArrives() {
        send("broken", "this is not an event");
        send("broken", "{\"eventId\": null}");
        send("broken", event("broken", "REFUND_REQUESTED", 1));
        waitFor("broken", 1);
        assertThat(setAside()).contains("this is not an event", "{\"eventId\": null}");
    }

    @Test
    void eventsWaitWhileTheDatabaseIsDown() throws Exception {
        // From another database, because this one is about to refuse everybody.
        JdbcClient server = JdbcClient.create(new DriverManagerDataSource("jdbc:postgresql://" + postgres.getHost()
                + ":" + postgres.getMappedPort(5432) + "/postgres", postgres.getUsername(), postgres.getPassword()));
        String database = postgres.getDatabaseName();
        server.sql("ALTER DATABASE \"" + database + "\" ALLOW_CONNECTIONS false").update();
        try {
            server.sql("SELECT pg_terminate_backend(pid) FROM pg_stat_activity WHERE datname = ?")
                    .param(database).query(Boolean.class).list();
            send("away", event("away", "REFUND_PAID", 1));
            // Longer than the tries that a broken event gets.
            Thread.sleep(5000);
            assertThatThrownBy(() -> store.latest("away")).isInstanceOf(CannotCreateTransactionException.class);
        } finally {
            server.sql("ALTER DATABASE \"" + database + "\" ALLOW_CONNECTIONS true").update();
        }
        waitFor("away", 1);
        assertThat(setAside()).noneMatch(event -> event.contains("\"away\""));
    }

    @Test
    void aLeadSeesOnlyTheirOwnShop() throws Exception {
        send("one", event("one", "REFUND_PAID", 1));
        send("two", event("two", "REFUND_PAID", 1));
        waitFor("one", 1);
        waitFor("two", 1);
        String answer = mvc.perform(get("/api/audit").header("Authorization", "Bearer " + token("one", "lead")))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(answer).contains("\"shop\":\"one\"").doesNotContain("\"shop\":\"two\"");
        mvc.perform(get("/api/audit").header("Authorization", "Bearer " + token("one", "customer")))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/audit")).andExpect(status().isUnauthorized());
        assertThat(app.sql("SELECT count(*) FROM refund_events").query(Long.class).single())
                .as("without a shop, the database shows nothing").isZero();
    }

    @Test
    void theServiceCannotRewriteHistory() {
        assertThatThrownBy(() -> app.sql("UPDATE refund_events SET amount = 0").update())
                .hasMessageContaining("permission denied");
        assertThatThrownBy(() -> app.sql("DELETE FROM refund_events").update())
                .hasMessageContaining("permission denied");
    }

    private void send(String shop, String event) {
        sender.send(RefundEventListener.TOPIC, shop, event).join();
    }

    private static String event(String shop, String type, long refund) {
        return """
                {"eventId": "%s", "type": "%s", "shop": "%s", "refundId": %d, "itemName": "Wireless headphones",
                 "reason": "DAMAGED", "amount": 91.50, "by": "lead", "at": "%s"}"""
                .formatted(UUID.randomUUID(), type, shop, refund, Instant.now());
    }

    private void waitFor(String shop, int events) {
        await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> assertThat(store.latest(shop)).hasSize(events));
    }

    private List<String> setAside() {
        try (var reader = new KafkaConsumer<>(Map.<String, Object>of("bootstrap.servers", kafka.getBootstrapServers(),
                "group.id", UUID.randomUUID().toString(), "auto.offset.reset", "earliest"),
                new StringDeserializer(), new StringDeserializer())) {
            reader.subscribe(List.of(RefundEventListener.BROKEN));
            List<String> found = new java.util.ArrayList<>();
            for (int i = 0; i < 5 && found.size() < 2; i++) {
                reader.poll(Duration.ofSeconds(1)).forEach(e -> found.add(e.value()));
            }
            return found;
        }
    }

    private static String token(String shop, String role) throws Exception {
        SignedJWT jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256), new JWTClaimsSet.Builder()
                .issuer(SecurityConfig.PLATFORM).audience(SecurityConfig.PLATFORM).subject("someone")
                .claim("shop", shop).claim("role", role)
                .expirationTime(Date.from(Instant.now().plusSeconds(60))).build());
        jwt.sign(new MACSigner(SECRET));
        return jwt.serialize();
    }
}
