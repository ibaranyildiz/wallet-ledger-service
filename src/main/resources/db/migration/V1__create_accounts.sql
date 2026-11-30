-- An account is a place where money can be held.
-- There is NO balance column on purpose: the balance is always calculated
-- from the ledger entries (added in the next step).
CREATE TABLE accounts (
    id          BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    owner_name  VARCHAR(100) NOT NULL,
    type        VARCHAR(20)  NOT NULL CHECK (type IN ('USER', 'EXTERNAL')),
    created_at  TIMESTAMPTZ  NOT NULL DEFAULT now()
);

-- The EXTERNAL account represents "the outside world" (a bank, a card, cash).
-- Deposits are transfers from this account, so it is the only account
-- that is allowed to go below zero. It is created here, once, not through the API.
INSERT INTO accounts (owner_name, type) VALUES ('External', 'EXTERNAL');
