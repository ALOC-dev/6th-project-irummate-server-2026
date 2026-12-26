package com.irummate.domain.matching.dto;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.annotation.OptBoolean;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

@NoArgsConstructor
@AllArgsConstructor
@Getter
@Setter
public class MatchingConfigDto {
    @NotNull
    @JsonFormat(pattern = "uuuu-MM-dd'T'HH:mm", lenient = OptBoolean.FALSE)
    @Schema(type = "string", format = "local-date-time", description = "한국 시간(KST), 분 단위", example = "2027-02-01T14:30")
    private LocalDateTime surveyStartDate;

    @NotNull
    @JsonFormat(pattern = "uuuu-MM-dd'T'HH:mm", lenient = OptBoolean.FALSE)
    @Schema(type = "string", format = "local-date-time", description = "한국 시간(KST), 분 단위", example = "2027-02-01T14:30")
    private LocalDateTime matchStartDate;

    @NotNull
    @JsonFormat(pattern = "uuuu-MM-dd'T'HH:mm", lenient = OptBoolean.FALSE)
    @Schema(type = "string", format = "local-date-time", description = "한국 시간(KST), 분 단위", example = "2027-02-01T14:30")
    private LocalDateTime matchEndDate;
}
