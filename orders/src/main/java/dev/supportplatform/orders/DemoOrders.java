package dev.supportplatform.orders;

import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/** Fills an empty database with made-up shops and orders. Dates are stored as "days ago" so they stay useful. */
@Component
class DemoOrders implements ApplicationRunner {

    private final ShopDb db;
    private final JsonMapper json;
    private final OrdersProperties properties;
    private final Clock clock;

    DemoOrders(ShopDb db, JsonMapper json, OrdersProperties properties, Clock clock) {
        this.db = db;
        this.json = json;
        this.properties = properties;
        this.clock = clock;
    }

    record SeedItem(String id, String name, String category, BigDecimal price, Boolean finalSale) {}

    record SeedOrder(
            String id, String customer, int placed, int expected, Integer delivered,
            BigDecimal shipping, String note, List<SeedItem> items) {}

    record SeedShop(String shop, String name, int faultDays, int changedMindDays, int lateDays,
            List<SeedOrder> orders) {}

    @Override
    public void run(ApplicationArguments args) throws IOException {
        List<SeedShop> seed;
        try (InputStream in = properties.seed().getInputStream()) {
            seed = json.readValue(in, new TypeReference<>() {});
        }
        seed.forEach(shop -> db.in(shop.shop(), sql -> {
            // Adding the shop first also decides who fills it, if two copies of the service start together.
            int added = sql.sql("INSERT INTO shops VALUES (?, ?, ?, ?, ?) ON CONFLICT DO NOTHING")
                    .params(shop.shop(), shop.name(), shop.faultDays(), shop.changedMindDays(), shop.lateDays())
                    .update();
            if (added == 1) {
                fill(shop, sql);
            }
            return added;
        }));
    }

    private void fill(SeedShop shop, JdbcClient sql) {
        LocalDate today = LocalDate.now(clock);
        for (SeedOrder order : shop.orders()) {
            sql.sql("INSERT INTO orders VALUES (?, ?, ?, ?, ?, ?, ?, ?)")
                    .params(shop.shop(), order.id(), order.customer(), today.minusDays(order.placed()),
                            today.minusDays(order.expected()),
                            order.delivered() == null ? null : today.minusDays(order.delivered()),
                            order.shipping(), order.note())
                    .update();
            for (SeedItem item : order.items()) {
                sql.sql("INSERT INTO items VALUES (?, ?, ?, ?, ?, ?, ?)")
                        .params(shop.shop(), item.id(), order.id(), item.name(), item.category(), item.price(),
                                Boolean.TRUE.equals(item.finalSale()))
                        .update();
            }
        }
    }
}
