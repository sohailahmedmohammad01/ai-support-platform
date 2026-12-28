package dev.supportplatform.gateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.supportplatform.gateway.GatewayProperties.Provider;
import dev.supportplatform.gateway.GatewayProperties.Shop;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

class RulesTests {

    private static final Provider CHEAP = new Provider("http://a", "m", "", 1, 2, Duration.ZERO, Duration.ZERO);
    private static final Provider DEAR = new Provider("http://b", "m", "", 3, 4, Duration.ZERO, Duration.ZERO);

    private final JsonMapper json = JsonMapper.builder().build();
    private final GatewayProperties properties = new GatewayProperties("s".repeat(32),
            Map.of("cheap", CHEAP, "dear", DEAR), Map.of("support", List.of("cheap", "dear")),
            Map.of("lamp", new Shop(60, 10, 1), "tea", new Shop(60, 10, 1)), 100, Duration.ofHours(1));

    private ObjectNode check(String body) {
        return ChatRequest.check(json.readTree(body), properties);
    }

    @Test
    void breakerOpensTriesOnceAndCloses() {
        AtomicLong now = new AtomicLong();
        Breaker breaker = new Breaker(2, Duration.ofSeconds(10), now::get);
        breaker.failed();
        assertThat(breaker.allow()).isTrue();
        breaker.failed();
        assertThat(breaker.allow()).isFalse();
        now.set(Duration.ofSeconds(11).toNanos());
        assertThat(breaker.allow()).isTrue();
        assertThat(breaker.allow()).as("only one request tries it").isFalse();
        breaker.failed();
        assertThat(breaker.allow()).isFalse();
        now.set(Duration.ofSeconds(22).toNanos());
        assertThat(breaker.allow()).isTrue();
        breaker.unknown();
        assertThat(breaker.allow()).as("a stopped try doesn't block the next one").isTrue();
        breaker.succeeded();
        assertThat(breaker.allow()).isTrue();
        assertThat(breaker.allow()).isTrue();
    }

    @Test
    void keysBelongToOneShop() {
        ShopKeys keys = new ShopKeys(properties);
        assertThat(keys.shop("Bearer " + keys.keyFor("lamp"))).isEqualTo("lamp");
        String stolen = "tea" + keys.keyFor("lamp").substring(4);
        for (String wrong : new String[] {null, "", "Bearer ", "Bearer lamp", "Bearer " + stolen,
                "Bearer " + keys.keyFor("closed-shop"), keys.keyFor("lamp")}) {
            assertThatThrownBy(() -> keys.shop(wrong)).isInstanceOf(GatewayException.class);
        }
    }

    @Test
    void setsAsideThePriceOfTheDearestProvider() {
        assertThat(Cost.atMost(List.of(CHEAP, DEAR), 88, 100)).isEqualTo((88 + 512) * 3 + 100 * 4);
        assertThat(Cost.of(new Provider("u", "m", "", 0.1, 0.4, Duration.ZERO, Duration.ZERO), 1, 1)).isEqualTo(1);
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "[]",
        "{\"model\":\"support\"}",
        "{\"model\":\"support\",\"messages\":[]}",
        "{\"model\":\"other\",\"messages\":[{\"role\":\"user\",\"content\":\"a\"}]}",
        "{\"model\":\"support\",\"n\":5,\"messages\":[{\"role\":\"user\",\"content\":\"a\"}]}",
        "{\"model\":\"support\",\"max_tokens\":0,\"messages\":[{\"role\":\"user\",\"content\":\"a\"}]}",
        "{\"model\":\"support\",\"web_search_options\":{},\"messages\":[{\"role\":\"user\",\"content\":\"a\"}]}",
        "{\"model\":\"support\",\"messages\":[{\"role\":\"user\",\"content\":[{\"type\":\"image_url\"}]}]}"})
    void refusesRequestsItCannotPrice(String body) {
        assertThatThrownBy(() -> check(body)).isInstanceOf(GatewayException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "\"max_tokens\":9999,", "\"max_completion_tokens\":9999,"})
    void alwaysLimitsTheLengthOfAnAnswer(String field) {
        ObjectNode request = check("{" + field + "\"model\":\"support\",\"messages\":[{\"role\":\"user\",\"content\":\"a\"}]}");
        assertThat(request.path("max_tokens").asInt()).isEqualTo(100);
        assertThat(request.has("max_completion_tokens")).isFalse();
    }

    @Test
    void remembersOnlyGeneralAnswersThatTheCallerAllows() {
        ObjectNode general = check("{\"model\":\"support\",\"messages\":[{\"role\":\"user\",\"content\":\"a\"}]}");
        assertThat(AnswerCache.mayRemember("shared", general)).isTrue();
        assertThat(AnswerCache.mayRemember(null, general)).isFalse();
        ObjectNode withTools = general.deepCopy();
        withTools.putArray("tools");
        assertThat(AnswerCache.mayRemember("shared", withTools)).isFalse();
        ObjectNode result = general.deepCopy();
        ((tools.jackson.databind.node.ArrayNode) result.path("messages")).addObject().put("role", "tool");
        assertThat(AnswerCache.mayRemember("shared", result)).isFalse();
    }
}
