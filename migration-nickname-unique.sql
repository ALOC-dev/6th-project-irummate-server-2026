-- Apply before deploying nickname validation. PostgreSQL only.
-- Run during maintenance: holds a write lock until COMMIT.
-- Existing duplicates keep the smallest user ID; others receive a UUID suffix.
BEGIN;
LOCK TABLE users IN SHARE ROW EXCLUSIVE MODE;
UPDATE users SET nickname = btrim(nickname) WHERE status <> 'WITHDRAWN';
DO $$
DECLARE
    duplicate_user RECORD;
    candidate TEXT;
BEGIN
    FOR duplicate_user IN
        SELECT id, nickname FROM (
            SELECT id, nickname,
                   row_number() OVER (PARTITION BY lower(btrim(nickname)) ORDER BY id) AS position
            FROM users WHERE status <> 'WITHDRAWN'
        ) ranked WHERE position > 1 ORDER BY id
    LOOP
        LOOP
            candidate := left(duplicate_user.nickname, 218) || '_' || gen_random_uuid()::text;
            EXIT WHEN NOT EXISTS (
                SELECT 1 FROM users WHERE status <> 'WITHDRAWN'
                AND lower(btrim(nickname)) = lower(candidate));
        END LOOP;
        UPDATE users SET nickname = candidate WHERE id = duplicate_user.id;
    END LOOP;
END $$;
CREATE UNIQUE INDEX IF NOT EXISTS uk_users_nickname_live
    ON users (lower(btrim(nickname))) WHERE status <> 'WITHDRAWN';
COMMIT;
