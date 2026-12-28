package dev.supportplatform.orders;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;
import org.springframework.stereotype.Repository;

/** Reads orders. Every query needs the shop and the customer, so nobody can read someone else's order. */
@Repository
class OrderStore {

    private final ShopDb db;

    OrderStore(ShopDb db) {
        this.db = db;
    }

    private record Row(String orderId, String id, String name, String category, java.math.BigDecimal price,
            boolean finalSale) {}

    List<Order> of(String shop, String customer) {
        return db.in(shop, sql -> {
            Map<String, List<Order.Item>> items = sql.sql("""
                    SELECT i.order_id, i.id, i.name, i.category, i.price, i.final_sale
                    FROM items i JOIN orders o ON o.shop = i.shop AND o.id = i.order_id
                    WHERE i.shop = ? AND o.customer = ? ORDER BY i.id""")
                    .params(shop, customer).query(Row.class).list().stream()
                    .collect(Collectors.groupingBy(Row::orderId, Collectors.mapping(
                            i -> new Order.Item(i.id(), i.name(), i.category(), i.price(), i.finalSale()),
                            Collectors.toList())));
            return sql.sql("SELECT * FROM orders WHERE shop = ? AND customer = ? ORDER BY placed_on DESC, id")
                    .params(shop, customer)
                    .query((row, n) -> new Order(
                            row.getString("id"),
                            row.getString("customer"),
                            row.getObject("placed_on", LocalDate.class),
                            row.getObject("expected_on", LocalDate.class),
                            row.getObject("delivered_on", LocalDate.class),
                            row.getBigDecimal("shipping"),
                            row.getString("note"),
                            items.getOrDefault(row.getString("id"), List.of())))
                    .list();
        });
    }

    Optional<Order> find(String shop, String customer, String orderId) {
        return of(shop, customer).stream().filter(order -> order.id().equals(orderId)).findFirst();
    }

    RefundPolicy.Rules rules(String shop) {
        return db.in(shop, sql -> sql.sql(
                "SELECT fault_days, changed_mind_days, late_days FROM shops WHERE shop = ?")
                .param(shop).query(RefundPolicy.Rules.class).single());
    }
}
