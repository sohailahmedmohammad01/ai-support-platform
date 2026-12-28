package dev.supportplatform.orders;

import java.util.function.Function;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/** The only way to the database. It names the shop first, and PostgreSQL then hides all others. */
@Component
class ShopDb {

    private final JdbcClient db;
    private final TransactionTemplate transaction;

    ShopDb(JdbcClient db, TransactionTemplate transaction) {
        this.db = db;
        this.transaction = transaction;
    }

    /** Runs in one transaction. The shop's name ends with it, so a pooled connection keeps nothing. */
    <T> T in(String shop, Function<JdbcClient, T> work) {
        return transaction.execute(status -> {
            db.sql("SELECT set_config('app.shop', ?, true)").param(shop).query(String.class).single();
            return work.apply(db);
        });
    }
}
