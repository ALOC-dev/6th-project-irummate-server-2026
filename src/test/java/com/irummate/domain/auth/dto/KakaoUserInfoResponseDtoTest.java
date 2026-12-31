package com.irummate.domain.auth.dto;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;

class KakaoUserInfoResponseDtoTest {

    private final JsonMapper mapper = JsonMapper.builder().build();

    @Test
    void ignoresUnexpectedKakaoProfileFields() throws Exception {
        KakaoUserInfoResponseDto user = mapper.readValue("""
                {"id":123,"kakao_account":{"email":"test@example.com",
                  "profile":{"nickname":"test","profile_image_url":"https://example.com/profile.png"}}}
                """, KakaoUserInfoResponseDto.class);

        assertThat(user.getId()).isEqualTo(123L);
        assertThat(user.getKakaoAccount().getEmail()).isEqualTo("test@example.com");
    }
}
