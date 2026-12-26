BEGIN;

ALTER TABLE dormitory_faq ADD COLUMN IF NOT EXISTS source_key varchar(100);

CREATE UNIQUE INDEX IF NOT EXISTS uk_dormitory_faq_source_key ON dormitory_faq(source_key);

COMMIT;
