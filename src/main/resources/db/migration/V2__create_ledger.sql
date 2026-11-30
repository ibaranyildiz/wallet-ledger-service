-- The code finds the EXTERNAL account by its type, so there must never be two of them.
-- This index allows any number of USER accounts but only one EXTERNAL account.
CREATE UNIQUE INDEX accounts_single_external ON accounts (type) WHERE type = 'EXTERNAL';

-- A transfer describes one money movement: who sent, who received, how much.
-- It is the "story". Balances are NOT calculated from this table.
CREATE TABLE transfers (
    id               BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    type             VARCHAR(20)    NOT NULL CHECK (type IN ('DEPOSIT', 'TRANSFER')),
    from_account_id  BIGINT         NOT NULL REFERENCES accounts (id),
    to_account_id    BIGINT         NOT NULL REFERENCES accounts (id),
    amount           NUMERIC(19, 2) NOT NULL CHECK (amount > 0),
    created_at       TIMESTAMPTZ    NOT NULL DEFAULT now(),
    CHECK (from_account_id <> to_account_id)
);

-- The ledger: one row per account per transfer. This is the source of truth.
-- Money leaving an account is negative, money arriving is positive.
-- The entries of one transfer always add up to zero.
-- An account's balance is SUM(amount) of its entries.
CREATE TABLE ledger_entries (
    id           BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    transfer_id  BIGINT         NOT NULL REFERENCES transfers (id),
    account_id   BIGINT         NOT NULL REFERENCES accounts (id),
    amount       NUMERIC(19, 2) NOT NULL CHECK (amount <> 0)
);

-- Makes "SUM of the entries of one account" fast, even with many rows.
CREATE INDEX ledger_entries_account_id ON ledger_entries (account_id);

-- The ledger is append-only: rows can be inserted, never changed or deleted.
-- A mistake is corrected by adding a new, reversing entry.
-- This trigger makes the database itself refuse UPDATE and DELETE,
-- so even a bug in our Java code cannot rewrite history.
CREATE FUNCTION reject_ledger_change() RETURNS trigger AS $$
BEGIN
    RAISE EXCEPTION 'ledger_entries is append-only: % is not allowed', TG_OP;
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER ledger_entries_append_only
    BEFORE UPDATE OR DELETE ON ledger_entries
    FOR EACH ROW EXECUTE FUNCTION reject_ledger_change();
