-- Every row belongs to one shop, and the keys include the shop. So an item can't point at another
-- shop's order, and two shops can both have an order 1001.
CREATE TABLE shops (
    shop              VARCHAR(40) PRIMARY KEY,
    name              VARCHAR(100) NOT NULL,
    fault_days        INT NOT NULL,
    changed_mind_days INT NOT NULL,
    late_days         INT NOT NULL
);

CREATE TABLE orders (
    shop         VARCHAR(40) NOT NULL REFERENCES shops,
    id           VARCHAR(20) NOT NULL,
    customer     VARCHAR(50) NOT NULL,
    placed_on    DATE NOT NULL,
    expected_on  DATE NOT NULL,
    delivered_on DATE,
    shipping     DECIMAL(10, 2) NOT NULL,
    note         VARCHAR(500),
    PRIMARY KEY (shop, id)
);
CREATE INDEX orders_of_customer ON orders (shop, customer);

CREATE TABLE items (
    shop       VARCHAR(40) NOT NULL,
    id         VARCHAR(20) NOT NULL,
    order_id   VARCHAR(20) NOT NULL,
    name       VARCHAR(100) NOT NULL,
    category   VARCHAR(20) NOT NULL,
    price      DECIMAL(10, 2) NOT NULL,
    final_sale BOOLEAN NOT NULL,
    PRIMARY KEY (shop, id),
    FOREIGN KEY (shop, order_id) REFERENCES orders
);
CREATE INDEX items_of_order ON items (shop, order_id);

CREATE TABLE refunds (
    id               BIGINT GENERATED ALWAYS AS IDENTITY,
    shop             VARCHAR(40) NOT NULL,
    item_id          VARCHAR(20) NOT NULL,
    reason           VARCHAR(20) NOT NULL,
    amount           DECIMAL(10, 2) NOT NULL,
    customer_message VARCHAR(1000) NOT NULL,
    status           VARCHAR(10) NOT NULL,
    requested_at     TIMESTAMP NOT NULL,
    decided_by       VARCHAR(50),
    decided_at       TIMESTAMP,
    PRIMARY KEY (shop, id),
    -- One refund for each item, ever, even if two requests arrive together.
    UNIQUE (shop, item_id),
    FOREIGN KEY (shop, item_id) REFERENCES items
);

-- Pretend payments. The primary key means a refund can only be paid once.
CREATE TABLE payments (
    shop      VARCHAR(40) NOT NULL,
    refund_id BIGINT NOT NULL,
    amount    DECIMAL(10, 2) NOT NULL,
    paid_at   TIMESTAMP NOT NULL,
    PRIMARY KEY (shop, refund_id),
    FOREIGN KEY (shop, refund_id) REFERENCES refunds
);

-- Customers who asked for a person.
CREATE TABLE handovers (
    id       BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    shop     VARCHAR(40) NOT NULL REFERENCES shops,
    at       TIMESTAMP NOT NULL,
    customer VARCHAR(50) NOT NULL,
    message  VARCHAR(1000) NOT NULL
);

CREATE TABLE activity (
    id     BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    shop   VARCHAR(40) NOT NULL REFERENCES shops,
    at     TIMESTAMP NOT NULL,
    who    VARCHAR(50) NOT NULL,
    action VARCHAR(30) NOT NULL,
    detail VARCHAR(500) NOT NULL
);

-- The service works as this role. It can't delete anything, change an amount, or edit the log.
DO $$ BEGIN
    IF NOT EXISTS (SELECT FROM pg_roles WHERE rolname = 'orders_app') THEN CREATE ROLE orders_app NOLOGIN; END IF;
END $$;
GRANT orders_app TO CURRENT_USER;
GRANT USAGE ON SCHEMA orders TO orders_app;
GRANT SELECT, INSERT ON shops, orders, items, refunds, payments, handovers, activity TO orders_app;
GRANT UPDATE (status, decided_by, decided_at) ON refunds TO orders_app;

-- The second wall: PostgreSQL shows and accepts only rows of the shop named in the transaction. With
-- no shop named, it shows nothing. A query that forgets its shop can't leak another one's data.
ALTER TABLE shops ENABLE ROW LEVEL SECURITY;
ALTER TABLE orders ENABLE ROW LEVEL SECURITY;
ALTER TABLE items ENABLE ROW LEVEL SECURITY;
ALTER TABLE refunds ENABLE ROW LEVEL SECURITY;
ALTER TABLE payments ENABLE ROW LEVEL SECURITY;
ALTER TABLE handovers ENABLE ROW LEVEL SECURITY;
ALTER TABLE activity ENABLE ROW LEVEL SECURITY;
CREATE POLICY one_shop ON shops USING (shop = current_setting('app.shop', true));
CREATE POLICY one_shop ON orders USING (shop = current_setting('app.shop', true));
CREATE POLICY one_shop ON items USING (shop = current_setting('app.shop', true));
CREATE POLICY one_shop ON refunds USING (shop = current_setting('app.shop', true));
CREATE POLICY one_shop ON payments USING (shop = current_setting('app.shop', true));
CREATE POLICY one_shop ON handovers USING (shop = current_setting('app.shop', true));
CREATE POLICY one_shop ON activity USING (shop = current_setting('app.shop', true));
