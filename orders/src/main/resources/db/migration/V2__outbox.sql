-- Events that must reach Kafka. They are saved in the same transaction as the refund, so a refund
-- never exists without its event, and an event never exists without its refund.
CREATE TABLE outbox (
    seq        BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    shop       VARCHAR(40) NOT NULL REFERENCES shops,
    refund_id  BIGINT NOT NULL,
    event      TEXT NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    sent_at    TIMESTAMPTZ
);
CREATE INDEX outbox_unsent ON outbox (seq) WHERE sent_at IS NULL;

ALTER TABLE outbox ENABLE ROW LEVEL SECURITY;
GRANT INSERT ON outbox TO orders_app;
CREATE POLICY one_shop ON outbox TO orders_app WITH CHECK (shop = current_setting('app.shop', true));

-- The relay sends the events of every shop, so it works as its own role. That role sees this table only.
DO $$ BEGIN
    IF NOT EXISTS (SELECT FROM pg_roles WHERE rolname = 'orders_relay') THEN CREATE ROLE orders_relay NOLOGIN; END IF;
END $$;
GRANT orders_relay TO CURRENT_USER;
GRANT USAGE ON SCHEMA orders TO orders_relay;
GRANT SELECT, UPDATE (sent_at) ON outbox TO orders_relay;
CREATE POLICY every_shop ON outbox TO orders_relay USING (true);
