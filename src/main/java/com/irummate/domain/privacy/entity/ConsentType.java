package com.irummate.domain.privacy.entity;

public enum ConsentType {
    PROFILE_COLLECTION("2.0"),
    AI_CERT_TRAINING("1.0"),
    TERMS_OF_SERVICE("2.0"),
    FAQ_OPENAI_TRANSFER("1.0"),
    CERTIFICATION_COLLECTION("1.0"),
    SURVEY_COLLECTION("1.0"),
    MATCH_PROFILE_PROVISION("1.0"),
    APPLE_LOGIN_TRANSFER("1.0"),
    PUSH_TRANSFER("1.0"),
    USAGE_ANALYTICS("1.0"),
    SURVEY_INTRO_COLLECTION("1.0"),
    CONTACT_PROVISION("1.0");

    public boolean inactive() {
        return switch (this) {
            case AI_CERT_TRAINING, APPLE_LOGIN_TRANSFER, PUSH_TRANSFER, USAGE_ANALYTICS -> true;
            default -> false;
        };
    }

    public boolean semesterScoped() {
        return switch (this) {
            case CERTIFICATION_COLLECTION, SURVEY_COLLECTION, SURVEY_INTRO_COLLECTION, MATCH_PROFILE_PROVISION -> true;
            default -> false;
        };
    }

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
