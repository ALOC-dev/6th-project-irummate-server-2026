BEGIN;
DO $$
DECLARE
    now_kst timestamp := CURRENT_TIMESTAMP AT TIME ZONE 'Asia/Seoul';
    second_half boolean := extract(month FROM now_kst) >= 7;
    semester text := extract(year FROM now_kst)::int || CASE WHEN second_half THEN '-2' ELSE '-1' END;
    semester_end timestamp := date_trunc('year', now_kst)
        + CASE WHEN second_half THEN interval '1 year' ELSE interval '6 months' END - interval '1 second';
    reviewer_ids bigint[] := ARRAY[]::bigint[];
    peer_ids bigint[] := ARRAY[]::bigint[];
    shared_post_uuid constant uuid := '25f46532-a778-4f89-9316-16af8b40c656';
    slot integer;
    candidate integer;
    letter text;
    login_name text;
    account_id bigint;
    reviewer_id bigint;
    sample_match_id bigint;
    sample_room_id bigint;
    sample_post_id bigint;
    post record;
    activity_time timestamp;
    member_ids bigint[];
BEGIN
    PERFORM pg_advisory_xact_lock(hashtextextended('irummate.google-play-review', 0));
    IF EXISTS (SELECT FROM recruitments WHERE public_id = shared_post_uuid) THEN
        RAISE NOTICE 'Google Play review fixtures already exist';
        RETURN;
    END IF;

    FOR slot IN 1..3 LOOP
        letter := chr(ascii('a') + slot - 1);
        FOR candidate IN 0..3 LOOP
            login_name := CASE WHEN candidate = 0 THEN 'irummate.review.google.' || letter
                               ELSE 'irummate.review.google.peer.' || letter || '.' || candidate END;
            INSERT INTO users (public_id, provider, oauth_id, email, nickname, role, status,
                               created_at, updated_at, age_confirmed_at, age_document_version)
            VALUES (gen_random_uuid(), 'REVIEW', login_name,
                CASE WHEN candidate = 0 THEN login_name || '@irummate.com' END,
                CASE WHEN candidate = 0 THEN '구글 심사 ' || upper(letter)
                     ELSE '구글 심사 상대 ' || upper(letter) || '-' || candidate END,
                'USER', 'ACTIVE', now_kst, now_kst, CURRENT_TIMESTAMP, '1.0')
            RETURNING id INTO account_id;

            INSERT INTO user_details (user_id, real_name, student_id, age, gender, department, phone_number)
            VALUES (account_id, '심사용 예시 프로필', 'GOOGLE-' || upper(letter) || '-' || candidate,
                22 + candidate, 'FEMALE', '심사용 예시 학과', '010-0000-' || (4000 + slot * 10 + candidate));

            INSERT INTO privacy_consents (user_id, terms_of_service_status, terms_of_service_document_version,
                terms_of_service_updated_at, profile_collection_status, profile_collection_document_version,
                profile_collection_updated_at, ai_cert_training_status)
            VALUES (account_id, 'AGREED', '2.0', CURRENT_TIMESTAMP, 'AGREED', '2.0', CURRENT_TIMESTAMP, 'NOT_DECIDED');

            INSERT INTO privacy_consent_history (user_id, consent_type, action, document_version, created_at, scope_key)
            SELECT account_id, fixture.consent_type, 'AGREE', fixture.version, CURRENT_TIMESTAMP, fixture.scope_key
            FROM (VALUES ('TERMS_OF_SERVICE', '2.0', 'GLOBAL'), ('PROFILE_COLLECTION', '2.0', 'GLOBAL'),
                         ('CERTIFICATION_COLLECTION', '1.0', semester), ('SURVEY_COLLECTION', '1.0', semester),
                         ('MATCH_PROFILE_PROVISION', '1.0', semester))
                AS fixture(consent_type, version, scope_key);

            INSERT INTO certifications (public_id, version, user_id, semester, certification_status,
                                        admin_comment, reviewed_at, expires_at, created_at)
            VALUES (gen_random_uuid(), 0, account_id, semester, 'APPROVED',
                    'Google Play 심사용 가상 계정', now_kst, semester_end, now_kst);

            INSERT INTO user_preferences (user_id, smoking_status, answers, visible_profile_fields, lifestyle_vector,
                is_completed, is_matched, created_at, updated_at, survey_updated_at, retention_until)
            VALUES (account_id, 1, jsonb_build_object('bedtime', greatest(1, candidate), 'snoring', 1,
                'sleepTalking', 1, 'organizingStyle', 1, 'eatingInRoom', 1, 'temperaturePreference', 1,
                'showerFrequency', 1, 'speakerStyle', 1, 'callInRoom', 1),
                '["BEDTIME","SNORING","SHOWER_FREQUENCY"]'::jsonb,
                (ARRAY[(greatest(1, candidate) - 1) / 4.0, 0, 0, 0, 0, 0, 0, 0, 0])::vector,
                true, false, now_kst, now_kst, now_kst, semester_end AT TIME ZONE 'Asia/Seoul');

            IF candidate = 0 THEN
                reviewer_id := account_id;
                reviewer_ids := array_append(reviewer_ids, reviewer_id);
                CONTINUE;
            END IF;
            IF candidate = 1 THEN
                peer_ids := array_append(peer_ids, account_id);
            END IF;

            INSERT INTO match_requests (user_low_id, user_high_id, user_low_preferences_id, user_high_preferences_id,
                user_low_status, user_high_status, match_percentage, created_at, active_pair,
                user_low_recommended_at, user_high_recommended_at)
            VALUES (reviewer_id, account_id, reviewer_id, account_id,
                CASE WHEN candidate = 1 THEN 'HEART' ELSE 'RECOMMENDED' END,
                CASE candidate WHEN 1 THEN 'FINAL_CONFIRMED' WHEN 2 THEN 'HEART' ELSE 'RECOMMENDED' END,
                CASE candidate WHEN 1 THEN 90 WHEN 2 THEN 85 ELSE 76 END, now_kst, true, now_kst, now_kst)
            RETURNING match_request_id INTO sample_match_id;

            IF candidate = 1 THEN
                INSERT INTO chat_rooms (match_request_id, type, status, created_at)
                VALUES (sample_match_id, 'MATCH', 'OPEN', now_kst) RETURNING id INTO sample_room_id;
                INSERT INTO chat_room_members (room_id, user_id, joined_at)
                VALUES (sample_room_id, reviewer_id, now_kst), (sample_room_id, account_id, now_kst);
                INSERT INTO chat_messages (room_id, sender_id, message, created_at)
                VALUES (sample_room_id, account_id, '안녕하세요! 앱 심사를 위한 샘플 채팅입니다.', now_kst);
            END IF;
        END LOOP;
    END LOOP;

    FOR post IN SELECT * FROM (VALUES
        ('89dc2c96-f5c2-4f3e-8fad-49279c60adbc'::uuid, 1, '[구글 심사 예시] 저녁 식사 메이트', 'MEAL', '학생식당 앞', 14, NULL::text, NULL::int),
        (shared_post_uuid, 2, '[구글 심사 예시] 주말 보드게임 모임', 'HOBBY', '기숙사 라운지', 15, NULL, NULL),
        ('df466e73-466a-4ea0-aedb-9a7aa92ee83c'::uuid, 3, '[구글 심사 예시] 간식 공동구매 연습', 'GROUP_BUY', '기숙사 로비', 16, 'SPLIT', 12000)
    ) AS sample(public_id, host_slot, title, category, place, days_until, price_type, amount) LOOP
        account_id := peer_ids[post.host_slot];
        member_ids := CASE WHEN post.public_id = shared_post_uuid
                           THEN ARRAY[account_id, reviewer_ids[1], reviewer_ids[2]]
                           ELSE ARRAY[account_id] END;
        activity_time := date_trunc('day', now_kst) + make_interval(days => post.days_until, hours => 18);

        INSERT INTO recruitments (public_id, author_id, title, category, status, visibility, place, activity_at,
            deadline_at, activity_reminded, now_participants, max_participants, price_type, amount, created_at, updated_at)
        VALUES (post.public_id, account_id, post.title, post.category, 'OPEN', 'VISIBLE', post.place, activity_time,
            activity_time - interval '30 minutes', false, cardinality(member_ids), 4,
            post.price_type, post.amount, now_kst, now_kst)
        RETURNING id INTO sample_post_id;

        INSERT INTO recruitment_participants (recruitment_id, user_id, role, status, joined_at, created_at, updated_at)
        SELECT sample_post_id, member.id, CASE WHEN member.id = account_id THEN 'HOST' ELSE 'MEMBER' END,
               'JOINED', now_kst, now_kst, now_kst FROM unnest(member_ids) AS member(id);

        INSERT INTO chat_rooms (recruitment_id, type, status, close_at, created_at)
        VALUES (sample_post_id, 'RECRUITMENT', 'OPEN', activity_time + interval '72 hours', now_kst)
        RETURNING id INTO sample_room_id;
        INSERT INTO chat_room_members (room_id, user_id, joined_at)
        SELECT sample_room_id, member.id, now_kst FROM unnest(member_ids) AS member(id);

        IF post.public_id = shared_post_uuid THEN
            RAISE NOTICE 'Google Play review A and B share room %: %', sample_room_id, post.title;
        END IF;
    END LOOP;
END $$;
COMMIT;
