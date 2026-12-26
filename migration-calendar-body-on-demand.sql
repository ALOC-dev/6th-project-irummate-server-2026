BEGIN;

ALTER TABLE dormitory_notices DROP COLUMN IF EXISTS body_text;

INSERT INTO calendar_extraction_jobs (notice_id, body_version, status, attempt_count, next_attempt_at)
SELECT id, body_version, 'PENDING', 0, CURRENT_TIMESTAMP
FROM dormitory_notices
ON CONFLICT (notice_id, body_version) DO NOTHING;

COMMIT;
