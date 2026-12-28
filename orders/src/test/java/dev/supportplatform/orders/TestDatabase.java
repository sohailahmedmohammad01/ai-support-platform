package dev.supportplatform.orders;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.postgresql.PostgreSQLContainer;

@TestConfiguration(proxyBeanMethods = false)
class TestDatabase {

    /** Reads and cleans up as the database's owner, who isn't limited to one shop. */
    record Owner(JdbcClient db) {
        JdbcClient.StatementSpec sql(String sql) {
            return db.sql(sql);
        }
    }

    @Bean @ServiceConnection
    PostgreSQLContainer postgres() {
        return new PostgreSQLContainer("postgres:18-alpine");
    }

    @Bean
    Owner owner(PostgreSQLContainer postgres) {
        return new Owner(JdbcClient.create(new DriverManagerDataSource(
                postgres.getJdbcUrl() + "&currentSchema=orders", postgres.getUsername(), postgres.getPassword())));
    }
}
