package com.irummate.domain.auth.dto;

import jakarta.validation.constraints.NotBlank;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Getter
@NoArgsConstructor
public class AppleLoginRequestDto {

    @NotBlank(message = "identityToken은 필수입니다.")
    private String identityToken;

    @NotBlank(message = "authorizationCode는 필수입니다.")
    private String authorizationCode;

    @NotBlank(message = "nonce는 필수입니다.")
    private String nonce;

    private Boolean ageConfirmed;
    private String ageDocumentVersion;

    // 최초 로그인 시 애플이 전달하는 선택 정보
    private String nickname;
}
