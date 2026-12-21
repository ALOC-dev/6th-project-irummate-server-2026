package com.irummate.domain.user.dto;

import lombok.Builder;
import lombok.Getter;

@Getter
@Builder
public class UserProfileUpdateResponseDto {

    @io.swagger.v3.oas.annotations.media.Schema(nullable = true, types = {"string", "null"})
    private final String nickname;
    private final String profileImageUrl;
}
