BEGIN;

ALTER TABLE apple_credentials ADD COLUMN IF NOT EXISTS revocation_failed_at TIMESTAMPTZ;
ALTER TABLE pending_signups ADD COLUMN IF NOT EXISTS revocation_failed_at TIMESTAMPTZ;

-- 기존 재시도 데이터에는 최초 실패 시각이 없으므로, 재시도가 시작될 수 있었던 시각부터 계산한다.
UPDATE pending_signups
SET revocation_failed_at = expires_at
WHERE provider = 'APPLE' AND revocation_retry_at IS NOT NULL AND revocation_failed_at IS NULL;

-- 기존 회원용 작업은 실패 여부를 기록하지 않았다. 미처리 계정은 새 코드에서 첫 실패를 기록한다.

COMMIT;
