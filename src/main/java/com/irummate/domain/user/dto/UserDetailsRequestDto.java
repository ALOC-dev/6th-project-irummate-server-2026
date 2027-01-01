package com.irummate.domain.user.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.util.UUID;

@Getter
@NoArgsConstructor
public class UserDetailsRequestDto {

    @NotBlank(message = "realName은 필수입니다.")
    @Size(max = 50, message = "realName은 50자를 초과할 수 없습니다.")
    private String realName;

    @NotBlank(message = "studentId는 필수입니다.")
    @Size(max = 20, message = "studentId는 20자를 초과할 수 없습니다.")
    private String studentId;

    @NotNull(message = "age는 필수입니다.")
    private Integer age;

    @NotBlank(message = "gender는 필수입니다.")
    @Pattern(regexp = "MALE|FEMALE", message = "gender는 MALE 또는 FEMALE이어야 합니다.")
    private String gender;

    @NotBlank(message = "department는 필수입니다.")
    @Size(max = 100, message = "department는 100자를 초과할 수 없습니다.")
    private String department;

    @NotBlank(message = "phoneNumber is required.")
    @Pattern(regexp = "^010-\\d{3,4}-\\d{4}$", message = "phoneNumber must match 010-1234-5678 format.")
    private String phoneNumber;
    private UUID verificationId;
}
