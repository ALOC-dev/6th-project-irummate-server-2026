package com.irummate.domain.privacy.entity;

public enum ConsentType {
    PROFILE_COLLECTION("1.0"),
    AI_CERT_TRAINING("1.0"),
    TERMS_OF_SERVICE("1.0"),
    FAQ_OPENAI_TRANSFER("1.0"),
    CERTIFICATION_COLLECTION("1.0"),
    SURVEY_COLLECTION("1.0"),
    MATCH_PROFILE_PROVISION("1.0"),
    APPLE_LOGIN_TRANSFER("1.0"),
    PUSH_TRANSFER("1.0"),
    USAGE_ANALYTICS("1.0");

    private final String currentVersion;

    ConsentType(String currentVersion) {
        this.currentVersion = currentVersion;
    }

    public String currentVersion() {
        return currentVersion;
    }

    public boolean isCurrentAgreement(ConsentChoice.Status status, String version) {
        return status == ConsentChoice.Status.AGREED && currentVersion.equals(version);
    }
}
