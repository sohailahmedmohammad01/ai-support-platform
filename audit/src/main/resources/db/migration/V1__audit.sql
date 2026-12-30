-- What happened to each refund, as told by the events. The event's own id is the key, so an event
-- that arrives twice is recorded once.
CREATE TABLE refund_events (
    event_id  UUID PRIMARY KEY,
    shop      VARCHAR(40) NOT NULL,
    refund_id BIGINT NOT NULL,
    type      VARCHAR(30) NOT NULL,
    item_name VARCHAR(100) NOT NULL,
    reason    VARCHAR(20) NOT NULL,
    amount    DECIMAL(10, 2) NOT NULL,
    by_whom   VARCHAR(50) NOT NULL,
    at        TIMESTAMPTZ NOT NULL
);
CREATE INDEX refund_events_of_shop ON refund_events (shop, at DESC);

-- The service can add events and read them. It can't change or delete one.
DO $$ BEGIN
    IF NOT EXISTS (SELECT FROM pg_roles WHERE rolname = 'audit_app') THEN CREATE ROLE audit_app NOLOGIN; END IF;
END $$;
GRANT audit_app TO CURRENT_USER;
GRANT USAGE ON SCHEMA audit TO audit_app;
GRANT SELECT, INSERT ON refund_events TO audit_app;

-- As in the order service, PostgreSQL shows only the rows of the shop named in the transaction.
ALTER TABLE refund_events ENABLE ROW LEVEL SECURITY;
CREATE POLICY one_shop ON refund_events USING (shop = current_setting('app.shop', true));
