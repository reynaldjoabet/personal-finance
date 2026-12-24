-- Removes what only the release before V2 needed. Run it once that release is no longer running:
-- its account upsert fails without accounts_external_uq.

SET lock_timeout = '5s';

ALTER TABLE accounts DROP CONSTRAINT IF EXISTS accounts_external_uq;

-- accounts_user_external_uq starts with user_id too, so it serves the same queries.
DROP INDEX CONCURRENTLY IF EXISTS accounts_user_idx;

-- From here on, a transaction without the bank's id is an error.
ALTER TABLE transactions ALTER COLUMN external_id DROP DEFAULT;

RESET lock_timeout;
