-- Deploy together with the onboarding nickname application changes.
-- Active account nicknames are preserved. Duplicate active names abort this transaction.
BEGIN;
LOCK TABLE users IN SHARE ROW EXCLUSIVE MODE;
ALTER TABLE users ALTER COLUMN nickname DROP NOT NULL;
UPDATE users SET nickname = NULL WHERE status = 'WITHDRAWN';
CREATE UNIQUE INDEX IF NOT EXISTS uk_users_nickname_live
    ON users (lower(btrim(nickname))) WHERE status <> 'WITHDRAWN';
COMMIT;
