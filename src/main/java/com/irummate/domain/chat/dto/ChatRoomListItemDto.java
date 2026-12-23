package com.irummate.domain.chat.dto;

import com.irummate.domain.chat.entity.ChatRoomStatus;
import com.irummate.domain.chat.entity.ChatRoomType;
import com.irummate.domain.matching.entity.MatchStatus;
import com.irummate.domain.recruitment.entity.RecruitmentCategory;

import java.time.LocalDateTime;
import java.util.UUID;

public record ChatRoomListItemDto(
        Long roomId,
        ChatRoomType type,
        Long partnerId,
        String partnerName,
        String partnerProfileImageUrl,
        ChatRoomStatus status,
        LocalDateTime closeAt,
        MatchStatus myMatchStatus,
        MatchStatus partnerMatchStatus,
        UUID recruitmentId,
        String recruitmentTitle,
        RecruitmentCategory recruitmentCategory,
        Integer participantCount,
        boolean hasBlockedParticipant
) {
}
