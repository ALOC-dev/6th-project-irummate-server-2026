-- 기존 DATE 컬럼을 한국 시간 기준 TIMESTAMP WITHOUT TIME ZONE으로 변경한다.
-- 기존 종료일은 하루 전체를 포함했으므로 다음 날 자정(종료 시각 제외)으로 보존한다.
-- 신규 DB에는 Hibernate가 생성하므로 기존 DATE 스키마가 있는 DB에서만 실행한다.
BEGIN;

DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM pg_attribute WHERE attrelid = to_regclass('matching_config')
               AND attname = 'survey_start_date' AND atttypid = 'date'::regtype AND NOT attisdropped) THEN
        ALTER TABLE matching_config ALTER COLUMN survey_start_date
            TYPE timestamp without time zone USING survey_start_date::timestamp;
    END IF;

    IF EXISTS (SELECT 1 FROM pg_attribute WHERE attrelid = to_regclass('matching_config')
               AND attname = 'match_start_date' AND atttypid = 'date'::regtype AND NOT attisdropped) THEN
        ALTER TABLE matching_config ALTER COLUMN match_start_date
            TYPE timestamp without time zone USING match_start_date::timestamp;
    END IF;

    IF EXISTS (SELECT 1 FROM pg_attribute WHERE attrelid = to_regclass('matching_config')
               AND attname = 'match_end_date' AND atttypid = 'date'::regtype AND NOT attisdropped) THEN
        ALTER TABLE matching_config ALTER COLUMN match_end_date
            TYPE timestamp without time zone USING (match_end_date::timestamp + INTERVAL '1 day');
    END IF;
END; $$;

COMMIT;
