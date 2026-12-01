-- Step 11: the transactional outbox.
--
-- Other services (for example the notification service of step 12) must hear about every
-- money movement. The event is written into this table in the SAME database transaction as the
-- transfer and its ledger entries. So there is never a transfer without an event, and never an
-- event without a transfer. A scheduled job (OutboxPublisher) then sends the waiting events to Kafka.
CREATE TABLE outbox_events (
    id            BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    -- The transfer this event is about; also the key of the Kafka message.
    -- UNIQUE: one transfer has exactly one event, even if the Java code has a bug.
    transfer_id   BIGINT      NOT NULL UNIQUE REFERENCES transfers (id),
    -- The message exactly as it is sent to Kafka. JSONB: PostgreSQL checks that it is valid JSON,
    -- and SQL can read single fields from it, e.g. payload->>'amount'.
    payload       JSONB       NOT NULL,
    created_at    TIMESTAMPTZ NOT NULL DEFAULT now(),
    -- Empty (NULL) until Kafka has confirmed that it stored the message.
    published_at  TIMESTAMPTZ
);

-- The publisher keeps asking "which events are not sent yet, oldest first?".
-- This partial index only contains those rows, so it stays small, however many events
-- have been sent already.
CREATE INDEX outbox_events_unpublished ON outbox_events (id) WHERE published_at IS NULL;
