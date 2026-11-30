package com.irummate.domain.user.dto;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Pattern;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Getter
@NoArgsConstructor
public class UserDetailsUpdateRequestDto {

    private String realName;
    private String studentId;

    private Integer age;

    @Pattern(regexp = "MALE|FEMALE", message = "gender는 MALE 또는 FEMALE이어야 합니다.")
    private String gender;
    private String department;
    private String phoneNumber;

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
