-- Allow every ConsentType value in privacy_consent_history. Keep this list in sync with ConsentType.
DO $$
BEGIN
    ALTER TABLE privacy_consent_history DROP CONSTRAINT IF EXISTS privacy_consent_history_consent_type_check;
    ALTER TABLE privacy_consent_history ADD CONSTRAINT privacy_consent_history_consent_type_check
        CHECK (consent_type IN ('PROFILE_COLLECTION', 'AI_CERT_TRAINING', 'TERMS_OF_SERVICE', 'FAQ_OPENAI_TRANSFER',
                               'CERTIFICATION_COLLECTION', 'SURVEY_COLLECTION', 'MATCH_PROFILE_PROVISION',
                               'APPLE_LOGIN_TRANSFER', 'PUSH_TRANSFER', 'USAGE_ANALYTICS', 'SURVEY_INTRO_COLLECTION', 'CONTACT_PROVISION'));
END $$;
