-- Step 6: every money movement stores the Idempotency-Key the client sent with it.
-- If the client sends the same request again (for example after a timeout),
-- we find the key here and return the first result instead of moving the money again.
ALTER TABLE transfers ADD COLUMN idempotency_key VARCHAR(100);

-- Transfers written before this migration have no key. They get a made-up, unique one,
-- so that the column can be NOT NULL for every row.
UPDATE transfers SET idempotency_key = 'before-v3-' || id;

ALTER TABLE transfers ALTER COLUMN idempotency_key SET NOT NULL;

-- The real guarantee: the database refuses a second transfer with the same key,
-- even when two requests arrive at exactly the same moment.
ALTER TABLE transfers ADD CONSTRAINT transfers_idempotency_key_unique UNIQUE (idempotency_key);
