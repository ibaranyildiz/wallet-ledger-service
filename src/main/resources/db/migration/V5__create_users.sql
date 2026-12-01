-- Step 10: people log in, and every user account belongs to one user.

-- The password itself is never stored, only its BCrypt hash (60 characters, starting with "$2a$").
-- UNIQUE: two people cannot have the same username. The Java code checks this first;
-- the constraint is the final guarantee when two registrations arrive at the same moment.
CREATE TABLE users (
    id             BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    username       VARCHAR(30)  NOT NULL UNIQUE,
    password_hash  VARCHAR(100) NOT NULL,
    created_at     TIMESTAMPTZ  NOT NULL DEFAULT now()
);

-- The owner of an account. Empty (NULL) for the EXTERNAL account, which belongs to nobody.
ALTER TABLE accounts ADD COLUMN user_id BIGINT REFERENCES users (id);

-- A USER account must have an owner; the EXTERNAL account must not have one.
-- NOT VALID: the rule is checked for every new or changed row, but not for the rows that already
-- exist. Accounts opened before this step have no owner, so nobody can use them any more
-- (every request for them gets 403). That is acceptable for this demo; a real system would
-- first assign those accounts to their owners and then run VALIDATE CONSTRAINT.
ALTER TABLE accounts ADD CONSTRAINT accounts_owner_matches_type
    CHECK ((type = 'USER' AND user_id IS NOT NULL) OR (type = 'EXTERNAL' AND user_id IS NULL)) NOT VALID;
