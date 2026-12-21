package com.irummate.domain.admin.dto;

public record AdminMonitoringUserResponseDto(
        String userId,
        String realName,
        @io.swagger.v3.oas.annotations.media.Schema(nullable = true, types = {"string", "null"})
        String nickname,
        long heartSentCount,
        long heartReceivedCount,
        long heartMatchedCount,
        boolean finalConfirmed,
        long openChatRoomCount,
        long closedChatRoomCount
) {
}
