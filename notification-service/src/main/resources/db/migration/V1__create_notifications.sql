-- The notification service has its own database. It never reads the wallet's tables;
-- everything it knows comes from the events on Kafka.

-- One message for one account, e.g. "You received 30.00 from account 54."
-- A real system would send it as an e-mail or a push message; here it is stored and logged.
CREATE TABLE notifications (
    id           BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    account_id   BIGINT         NOT NULL,
    transfer_id  BIGINT         NOT NULL,
    amount       NUMERIC(19, 2) NOT NULL,
    message      VARCHAR(200)   NOT NULL,
    created_at   TIMESTAMPTZ    NOT NULL DEFAULT now()
);

-- The ids of the events that were already handled (idempotent consumer).
-- Kafka delivers "at least once", so the same event can arrive twice. Before handling an event,
-- the service looks for its id here; if it is there, the event is a repeat and is skipped.
-- PRIMARY KEY: even if two copies of the service handle the same event at the same moment,
-- the database accepts its id only once, and the second transaction is rolled back.
CREATE TABLE processed_events (
    event_id      UUID        PRIMARY KEY,
    processed_at  TIMESTAMPTZ NOT NULL DEFAULT now()
);
