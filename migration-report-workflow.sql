ALTER TABLE user_reports ADD COLUMN IF NOT EXISTS status VARCHAR(20) NOT NULL DEFAULT 'PENDING';
ALTER TABLE user_reports ADD COLUMN IF NOT EXISTS source_id VARCHAR(64);
ALTER TABLE user_reports ADD COLUMN IF NOT EXISTS reviewed_by BIGINT;
ALTER TABLE user_reports ADD COLUMN IF NOT EXISTS reviewed_at TIMESTAMP;
ALTER TABLE user_reports ADD COLUMN IF NOT EXISTS admin_note VARCHAR(500);
CREATE INDEX IF NOT EXISTS idx_user_reports_reporter_reported_created ON user_reports (reporter_id, reported_id, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_user_reports_reporter_created ON user_reports (reporter_id, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_user_reports_status_created ON user_reports (status, created_at DESC);
