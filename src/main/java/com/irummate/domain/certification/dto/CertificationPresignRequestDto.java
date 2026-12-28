package com.irummate.domain.certification.dto;

import com.irummate.global.s3.S3Utils;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Getter
@NoArgsConstructor
public class CertificationPresignRequestDto {

    @NotBlank(message = "fileName is required.")
    private String fileName;

    @NotBlank(message = "contentType is required.")
    private String contentType;

    @NotNull(message = "fileSize is required.")
    @Min(value = 1, message = "fileSize must be at least 1 byte.")
    @Max(value = S3Utils.MAX_IMAGE_SIZE_BYTES, message = "fileSize must not exceed 5MB.")
    private Long fileSize;
}
