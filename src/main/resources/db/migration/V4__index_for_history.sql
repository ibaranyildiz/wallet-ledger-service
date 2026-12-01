-- Step 7: the history of an account is read like this:
--   WHERE account_id = ? ORDER BY id DESC  (newest first, one page at a time)
-- This index is sorted by account and then by id (newest first), so PostgreSQL can read
-- one page straight from the index without sorting all the entries of the account.
CREATE INDEX ledger_entries_account_id_id_desc ON ledger_entries (account_id, id DESC);

-- The old index on (account_id) alone is now redundant: the new one also starts with account_id,
-- so it serves the balance query (SUM per account) just as well.
DROP INDEX ledger_entries_account_id;
