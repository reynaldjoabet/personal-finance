-- Gives each transaction the bank's own id, so that a sync can tell which ones are already stored,
-- and makes an account's external id unique per user instead of for everyone.
--
-- Works with the previous release still running. Run it before deploying the new one, with psql or
-- another tool that doesn't put the file in a transaction (CREATE INDEX CONCURRENTLY refuses one).
-- It can be run again if it stops halfway; drop an index that was left INVALID first.

SET lock_timeout = '5s';

-- The bank's ids of the rows already here are unknown, so they get a placeholder. The next sync
-- replaces it when it sees the same transaction again (Transactions.claimLegacy). The previous
-- release doesn't fill in the column, so until V3 its new rows get one too.
-- This rewrites the table, and blocks its readers and writers meanwhile.
ALTER TABLE transactions
    ADD COLUMN IF NOT EXISTS external_id VARCHAR(128) NOT NULL DEFAULT ('legacy:' || uuidv7())
        CONSTRAINT transactions_external_id_chk CHECK (btrim(external_id) <> '');

-- Syncs overlap (each reads the last 90 days): this stops them storing a transaction twice.
CREATE UNIQUE INDEX CONCURRENTLY IF NOT EXISTS transactions_external_uq
    ON transactions (account_id, external_id);

-- Per user: two people can both connect a joint account, and neither may change the other's row.
-- Until V3 removes the old key, the second one to connect it still gets an error.
CREATE UNIQUE INDEX CONCURRENTLY IF NOT EXISTS accounts_user_external_uq
    ON accounts (user_id, provider, external_id);

RESET lock_timeout;
