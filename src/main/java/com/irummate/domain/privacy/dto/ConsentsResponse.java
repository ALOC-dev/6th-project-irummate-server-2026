package com.irummate.domain.privacy.dto;

import com.irummate.domain.privacy.entity.ConsentType;

import java.time.Instant;
import java.util.List;

public record ConsentsResponse(List<ConsentView> consents, List<ContactContext> contactContexts) {
    public record ContactContext(java.util.UUID pairRef, long revision, String semester, String partnerId,
                                 String partnerNickname, String myName, String myPhone, String status,
                                 Long decisionId, boolean available, boolean canAgree) {}

    public record ConsentView(ConsentType type, boolean required, String status, String documentVersion,
                              String currentDocumentVersion, Instant updatedAt, String requirement, String scopeRef, Long decisionId, boolean active) {
    }
}
