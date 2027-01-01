BEGIN;

CREATE TABLE IF NOT EXISTS phone_verifications (
    user_id BIGINT PRIMARY KEY REFERENCES users (id) ON DELETE CASCADE,
    verification_id UUID NOT NULL,
    phone_number VARCHAR(11) NOT NULL,
    message_body VARCHAR(80) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL,
    expires_at TIMESTAMPTZ NOT NULL,
    last_checked_at TIMESTAMPTZ,
    check_count INTEGER NOT NULL,
    verified BOOLEAN NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_phone_verifications_expiry ON phone_verifications (expires_at);

COMMIT;
