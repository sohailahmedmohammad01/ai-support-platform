package dev.supportplatform.orders;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.kafka.KafkaContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Refund events, with a real Kafka. The tests send by hand, so nothing depends on timing. */
@SpringBootTest(properties = {"orders.jwt-secret=a-test-secret-with-at-least-32-characters",
        "orders.demo-password=a-test-password", "orders.publish-every=1h",
        "spring.kafka.producer.properties.max.block.ms=2000",
        "spring.kafka.producer.properties.request.timeout.ms=1000",
        "spring.kafka.producer.properties.delivery.timeout.ms=2000"})
@Import({TestDatabase.class, OutboxTests.Broker.class})
class OutboxTests {

    @TestConfiguration(proxyBeanMethods = false)
    static class Broker {
        @Bean @ServiceConnection
        KafkaContainer kafka() {
            return new KafkaContainer("apache/kafka:4.4.0");
        }
    }

    @Autowired RefundService refunds;
    @Autowired OutboxRelay relay;
    @Autowired TransactionTemplate transaction;
    @Autowired JdbcClient app;
    @Autowired TestDatabase.Owner owner;
    @Autowired KafkaContainer kafka;
    @Autowired JsonMapper json;

    @BeforeEach
    void start() {
        for (String table : List.of("payments", "refunds", "outbox")) {
            owner.sql("DELETE FROM " + table).update();
        }
    }

    @Test
    void aRequestAndItsDecisionArriveInOrder() {
        long id = request("1001-1", "Wireless headphones");
        refunds.decide("lamp-shop", id, true, "lead");
        assertThat(relay.publish()).isEqualTo(2);
        assertThat(relay.publish()).as("nothing is sent twice").isZero();

        List<ConsumerRecord<String, String>> events = eventsOf(id, 2);
        assertThat(events).extracting(ConsumerRecord::partition).containsOnly(events.get(0).partition());
        assertThat(events).extracting(e -> json.readTree(e.value()).get("type").asString())
                .containsExactly("REFUND_REQUESTED", "REFUND_PAID");
        JsonNode paid = json.readTree(events.get(1).value());
        assertThat(paid.get("shop").asString()).isEqualTo("lamp-shop");
        assertThat(paid.get("amount").decimalValue()).isEqualByComparingTo("91.50");
        assertThat(paid.get("by").asString()).isEqualTo("lead");
        assertThat(events).as("the customer's words stay in the order service")
                .noneMatch(e -> e.value().contains("arrived broken"));
    }

    @Test
    void askingOrDecidingTwiceGivesNoExtraEvent() {
        long id = request("1001-1", "Wireless headphones");
        request("1001-1", "Wireless headphones");
        refunds.decide("lamp-shop", id, false, "lead");
        refunds.decide("lamp-shop", id, true, "lead");
        assertThat(waiting()).isEqualTo(2);
    }

    @Test
    void aRefundThatIsNotSavedLeavesNoEvent() {
        transaction.executeWithoutResult(status -> {
            request("1001-1", "Wireless headphones");
            status.setRollbackOnly();
        });
        assertThat(refunds.all("lamp-shop")).isEmpty();
        assertThat(waiting()).isZero();
    }

    @Test
    void refundsKeepWorkingWhileKafkaIsDownAndNoEventIsLost() {
        var docker = kafka.getDockerClient();
        docker.pauseContainerCmd(kafka.getContainerId()).exec();
        long id;
        try {
            id = request("1001-1", "Wireless headphones");
            assertThat(refunds.decide("lamp-shop", id, true, "lead")).isPresent();
            assertThatThrownBy(relay::publish).isInstanceOf(RuntimeException.class);
            assertThat(waiting()).isEqualTo(2);
        } finally {
            docker.unpauseContainerCmd(kafka.getContainerId()).exec();
        }
        for (int i = 0; i < 20 && waiting() > 0; i++) {
            relay.run();
        }
        assertThat(waiting()).isZero();
        assertThat(eventsOf(id, 2)).extracting(e -> json.readTree(e.value()).get("type").asString())
                .contains("REFUND_REQUESTED", "REFUND_PAID");
    }

    @Test
    void theRelayCanReadNothingButTheOutbox() {
        assertThatThrownBy(() -> transaction.executeWithoutResult(status -> {
            app.sql("SET LOCAL ROLE orders_relay").update();
            app.sql("SELECT count(*) FROM refunds").query(Long.class).single();
        })).hasMessageContaining("permission denied");
    }

    private long request(String itemId, String itemName) {
        return refunds.request("lamp-shop", "aisha", "1001", itemId, itemName, Reason.DAMAGED, "It arrived broken")
                .refund().id();
    }

    private long waiting() {
        return owner.sql("SELECT count(*) FROM outbox WHERE sent_at IS NULL").query(Long.class).single();
    }

    private List<ConsumerRecord<String, String>> eventsOf(long refund, int atLeast) {
        try (var reader = new KafkaConsumer<>(Map.<String, Object>of("bootstrap.servers", kafka.getBootstrapServers(),
                "group.id", UUID.randomUUID().toString(), "auto.offset.reset", "earliest"),
                new StringDeserializer(), new StringDeserializer())) {
            reader.subscribe(List.of(OutboxRelay.TOPIC));
            List<ConsumerRecord<String, String>> found = new ArrayList<>();
            for (int i = 0; i < 20 && found.size() < atLeast; i++) {
                reader.poll(Duration.ofSeconds(1)).forEach(e -> {
                    if (e.key().equals("lamp-shop:" + refund)) {
                        found.add(e);
                    }
                });
            }
            return found;
        }
    }
}
