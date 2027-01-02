\set ON_ERROR_STOP on
BEGIN;

-- Apply after deploying a server that recognizes the REVIEW provider.
ALTER TABLE users DROP CONSTRAINT IF EXISTS users_provider_check;
ALTER TABLE users ADD CONSTRAINT users_provider_check
    CHECK (provider IN ('KAKAO', 'APPLE', 'REVIEW'));

DO $$
DECLARE
    today timestamp := CURRENT_TIMESTAMP AT TIME ZONE 'Asia/Seoul';
    half_start timestamp := date_trunc('year', today)
        + CASE WHEN extract(month FROM today) <= 6 THEN interval '0 months' ELSE interval '6 months' END;
    half_end timestamp := half_start + interval '6 months' - interval '1 second';
    semester_key text := extract(year FROM today)::int::text
        || CASE WHEN extract(month FROM today) <= 6 THEN '-1' ELSE '-2' END;
    slot text;
    login_name text;
    peer_name text;
    demo_user_id bigint;
    reviewer_id bigint;
    peer_id bigint;
    match_id bigint;
    fixture_room_id bigint;
BEGIN
    FOREACH slot IN ARRAY ARRAY['a', 'b', 'c'] LOOP
        login_name := 'irummate.review.' || slot;
        peer_name := 'irummate.review.peer.' || slot;

        INSERT INTO users (public_id, provider, oauth_id, email, nickname, role, status,
                           created_at, updated_at, age_confirmed_at, age_document_version)
        VALUES
            (gen_random_uuid(), 'REVIEW', login_name, login_name || '@irummate.com',
             '스토어 심사 ' || upper(slot), 'USER', 'ACTIVE', today, today, CURRENT_TIMESTAMP, '1.0'),
            (gen_random_uuid(), 'REVIEW', peer_name, NULL,
             '심사 예시 상대 ' || upper(slot), 'USER', 'ACTIVE', today, today, CURRENT_TIMESTAMP, '1.0')
        ON CONFLICT (provider, oauth_id) DO NOTHING;

        SELECT id INTO STRICT reviewer_id FROM users
        WHERE provider = 'REVIEW' AND oauth_id = login_name AND role = 'USER' AND status = 'ACTIVE';
        SELECT id INTO STRICT peer_id FROM users
        WHERE provider = 'REVIEW' AND oauth_id = peer_name AND role = 'USER' AND status = 'ACTIVE';

        FOREACH demo_user_id IN ARRAY ARRAY[reviewer_id, peer_id] LOOP
            INSERT INTO user_details (user_id, real_name, student_id, age, gender, department, phone_number)
            VALUES (demo_user_id, '심사용 예시 프로필',
                    CASE WHEN demo_user_id = reviewer_id THEN 'REVIEW-' ELSE 'REVIEW-PEER-' END || upper(slot),
                    22, 'FEMALE', '심사용 예시 학과',
                    '010-0000-' || CASE WHEN demo_user_id = reviewer_id THEN '100' ELSE '200' END
                        || (ascii(slot) - ascii('a') + 1)::text)
            ON CONFLICT (user_id) DO NOTHING;

            INSERT INTO privacy_consents (user_id, terms_of_service_status, terms_of_service_document_version,
                terms_of_service_updated_at, profile_collection_status, profile_collection_document_version,
                profile_collection_updated_at, ai_cert_training_status)
            VALUES (demo_user_id, 'AGREED', '2.0', CURRENT_TIMESTAMP,
                'AGREED', '2.0', CURRENT_TIMESTAMP, 'NOT_DECIDED')
            ON CONFLICT (user_id) DO NOTHING;

            INSERT INTO privacy_consent_history (user_id, consent_type, action, document_version, created_at, scope_key)
            SELECT demo_user_id, fixture.consent_type, 'AGREE', fixture.document_version,
                   CURRENT_TIMESTAMP, fixture.scope_key
            FROM (VALUES ('TERMS_OF_SERVICE', '2.0', 'GLOBAL'), ('PROFILE_COLLECTION', '2.0', 'GLOBAL'),
                         ('CERTIFICATION_COLLECTION', '1.0', semester_key), ('SURVEY_COLLECTION', '1.0', semester_key),
                         ('MATCH_PROFILE_PROVISION', '1.0', semester_key))
                AS fixture(consent_type, document_version, scope_key)
            WHERE NOT EXISTS (
                SELECT FROM privacy_consent_history history
                WHERE history.user_id = demo_user_id AND history.consent_type = fixture.consent_type
                  AND history.scope_key = fixture.scope_key
            );

            INSERT INTO certifications (public_id, version, user_id, semester, certification_status,
                                        admin_comment, reviewed_at, expires_at, created_at)
            VALUES (gen_random_uuid(), 0, demo_user_id, semester_key, 'APPROVED',
                    'App Store 심사용 가상 계정', today, half_end, today)
            ON CONFLICT (user_id, semester) DO NOTHING;

            -- A confirmed pairing keeps the fixture out of the live recommendation pool.
            INSERT INTO user_preferences (user_id, smoking_status, answers, visible_profile_fields,
                lifestyle_vector, is_completed, is_matched, created_at, updated_at, survey_updated_at, retention_until)
            VALUES (demo_user_id, 1,
                '{"bedtime":1,"snoring":1,"sleepTalking":1,"organizingStyle":1,"eatingInRoom":1,
                  "temperaturePreference":1,"showerFrequency":1,"speakerStyle":1,"callInRoom":1}'::jsonb,
                '["BEDTIME","SNORING","SHOWER_FREQUENCY"]'::jsonb, '[0,0,0,0,0,0,0,0,0]',
                true, true, today, today, today, half_end AT TIME ZONE 'Asia/Seoul')
            ON CONFLICT (user_id) DO NOTHING;
        END LOOP;

        INSERT INTO match_requests (user_low_id, user_high_id, user_low_preferences_id, user_high_preferences_id,
            user_low_status, user_high_status, match_percentage, created_at, active_pair,
            pair_ref, contact_revision, confirmed_semester)
        VALUES (least(reviewer_id, peer_id), greatest(reviewer_id, peer_id),
            least(reviewer_id, peer_id), greatest(reviewer_id, peer_id),
            'FINAL_CONFIRMED', 'FINAL_CONFIRMED', 90, today, true, gen_random_uuid(), 1, semester_key)
        ON CONFLICT (user_low_id, user_high_id, active_pair) DO NOTHING;

        SELECT match_request_id INTO STRICT match_id FROM match_requests
        WHERE user_low_id = least(reviewer_id, peer_id) AND user_high_id = greatest(reviewer_id, peer_id)
          AND active_pair = true;

        INSERT INTO chat_rooms (match_request_id, type, status, created_at)
        VALUES (match_id, 'MATCH', 'OPEN', today)
        ON CONFLICT (match_request_id) DO NOTHING;

        SELECT id INTO STRICT fixture_room_id FROM chat_rooms WHERE match_request_id = match_id;

        INSERT INTO chat_room_members (room_id, user_id, joined_at)
        VALUES (fixture_room_id, reviewer_id, today), (fixture_room_id, peer_id, today)
        ON CONFLICT (room_id, user_id) DO NOTHING;

        INSERT INTO chat_messages (room_id, sender_id, client_message_id, message, created_at)
        VALUES (fixture_room_id, peer_id, 'd15c65db-56c3-4c75-aa73-a485f1fab821',
                '안녕하세요! 앱 심사를 위한 샘플 채팅입니다.', today)
        ON CONFLICT (room_id, sender_id, client_message_id) DO NOTHING;

        RAISE NOTICE '%: current semester %, chat room %', login_name, semester_key, fixture_room_id;
    END LOOP;
END $$;

COMMIT;
