-- Apple 로그인 지원을 위한 users 테이블 마이그레이션
-- 1. provider 컬럼 추가 (기존 회원은 KAKAO)
ALTER TABLE users
    ADD COLUMN IF NOT EXISTS provider VARCHAR(20) NOT NULL DEFAULT 'KAKAO';

-- 2. 기존 oauth_id 단독 유니크 제약 및 email 유니크 제약 제거
ALTER TABLE users DROP CONSTRAINT IF EXISTS users_oauth_id_key;
ALTER TABLE users DROP CONSTRAINT IF EXISTS uk_users_oauth_id;
ALTER TABLE users DROP CONSTRAINT IF EXISTS users_email_key;
ALTER TABLE users DROP CONSTRAINT IF EXISTS uk_users_email;

-- 3. (provider, oauth_id) 복합 유니크 제약 추가
DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_constraint
                   WHERE conname = 'uk_users_provider_oauth_id'
                     AND conrelid = 'users'::regclass) THEN
        ALTER TABLE users
            ADD CONSTRAINT uk_users_provider_oauth_id UNIQUE (provider, oauth_id);
    END IF;
END $$;

CREATE TABLE IF NOT EXISTS apple_credentials (
    user_id BIGINT PRIMARY KEY REFERENCES users(id),
    client_id VARCHAR(255) NOT NULL,
    encrypted_refresh_token TEXT NOT NULL,
    revocation_pending BOOLEAN NOT NULL DEFAULT FALSE,
    updated_at TIMESTAMPTZ NOT NULL,
    version BIGINT
);
