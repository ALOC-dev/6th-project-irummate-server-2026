-- Check existing data first. Resolve duplicate groups before creating this index.
-- SELECT count(*) FROM (
--     SELECT 1 FROM user_details
--     GROUP BY regexp_replace(phone_number, '[^0-9]', '', 'g')
--     HAVING count(*) > 1
-- ) duplicate_groups;
-- When applying to a live database, run this file outside an explicit transaction.
CREATE UNIQUE INDEX CONCURRENTLY IF NOT EXISTS uk_user_details_phone_number_digits
    ON user_details (regexp_replace(phone_number, '[^0-9]', '', 'g'));
