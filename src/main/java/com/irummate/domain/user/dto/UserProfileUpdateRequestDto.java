package com.irummate.domain.user.dto;

import jakarta.validation.constraints.AssertTrue;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Getter
@NoArgsConstructor
public class UserProfileUpdateRequestDto {

    private static final String PROFILE_AVATAR_PATTERN = "^profile-avatar-([1-9]|[1-4][0-9]|5[0-3])\\.png$";

    private String nickname;
    private String profileImageUrl;

    @AssertTrue(message = "Nickname must contain 2-10 Korean letters, English letters or digits.")
    public boolean isNicknameValid() {
        return nickname == null || nickname.matches("[\uAC00-\uD7A3a-zA-Z0-9]{2,10}");
    }

    @AssertTrue(message = "profileImageUrl은 공백일 수 없습니다.")
    public boolean isProfileImageUrlValid() {
        return profileImageUrl == null || profileImageUrl.matches(PROFILE_AVATAR_PATTERN);
    }
}
