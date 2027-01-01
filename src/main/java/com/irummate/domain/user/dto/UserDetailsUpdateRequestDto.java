package com.irummate.domain.user.dto;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.util.UUID;

@Getter
@NoArgsConstructor
public class UserDetailsUpdateRequestDto {

    @Size(max = 50, message = "realName은 50자를 초과할 수 없습니다.")
    private String realName;
    @Size(max = 20, message = "studentId는 20자를 초과할 수 없습니다.")
    private String studentId;

    private Integer age;

    @Pattern(regexp = "MALE|FEMALE", message = "gender는 MALE 또는 FEMALE이어야 합니다.")
    private String gender;
    @Size(max = 100, message = "department는 100자를 초과할 수 없습니다.")
    private String department;
    private String phoneNumber;
    private UUID verificationId;

    @AssertTrue(message = "realName cannot be blank.")
    public boolean isRealNameValid() {
        return realName == null || !realName.isBlank();
    }

    @AssertTrue(message = "studentId cannot be blank.")
    public boolean isStudentIdValid() {
        return studentId == null || !studentId.isBlank();
    }

    @AssertTrue(message = "department cannot be blank.")
    public boolean isDepartmentValid() {
        return department == null || !department.isBlank();
    }

    @AssertTrue(message = "phoneNumber cannot be blank.")
    public boolean isPhoneNumberValid() {
        return phoneNumber == null || phoneNumber.matches("^010-\\d{3,4}-\\d{4}$");
    }

    @AssertTrue(message = "At least one field must be provided.")
    public boolean hasAnyField() {
        return realName != null
                || studentId != null
                || age != null
                || gender != null
                || department != null
                || phoneNumber != null;
    }
}
