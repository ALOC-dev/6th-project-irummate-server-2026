-- Apply before deploying withdrawal content removal.
-- Visible group-buy posts still require a positive price.
BEGIN;

SET LOCAL lock_timeout = '5s';

ALTER TABLE recruitments DROP CONSTRAINT IF EXISTS ck_recruitments_price;
ALTER TABLE recruitments ADD CONSTRAINT ck_recruitments_price CHECK (
    (category = 'GROUP_BUY'
        AND price_type IS NOT NULL AND amount IS NOT NULL AND amount > 0)
    OR (category <> 'GROUP_BUY'
        AND price_type IS NULL AND amount IS NULL)
    OR (category = 'GROUP_BUY'
        AND visibility = 'HIDDEN'
        AND hidden_reason IS NOT NULL
        AND title = '삭제된 모집글입니다.'
        AND place IS NULL
        AND price_type IS NULL AND amount IS NULL)
);

COMMIT;
