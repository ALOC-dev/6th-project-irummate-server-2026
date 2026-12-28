package com.irummate.global.s3;

import com.irummate.domain.certification.dto.CertificationPresignRequestDto;
import com.irummate.global.exception.BusinessException;
import com.irummate.global.exception.ErrorCode;
import jakarta.validation.Validation;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;
import software.amazon.awssdk.services.s3.presigner.model.PutObjectPresignRequest;

import java.lang.reflect.Field;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class S3UtilsUploadUrlTest {
    @Test
    void signsExactContentLengthAndHeaders() throws Exception {
        S3Presigner presigner = mock(S3Presigner.class);
        when(presigner.presignPutObject(any(PutObjectPresignRequest.class))).thenAnswer(invocation -> {
            Object response = mock(invocation.getMethod().getReturnType());
            when(response.getClass().getMethod("url").invoke(response)).thenReturn(java.net.URI.create("https://example.test/upload").toURL());
            return response;
        });
        S3Utils utils = new S3Utils(presigner, mock(S3Client.class));
        set(utils, "bucket", "bucket"); set(utils, "region", "ap-northeast-2");

        utils.createUploadUrl("image.png", "image/png", "certifications", 1024L);
        ArgumentCaptor<PutObjectPresignRequest> captor = ArgumentCaptor.forClass(PutObjectPresignRequest.class);
        verify(presigner).presignPutObject(captor.capture());
        PutObjectRequest request = captor.getValue().putObjectRequest();
        assertEquals(1024L, request.contentLength());
        assertEquals("image/png", request.contentType());
        assertEquals("*", request.ifNoneMatch());
    }

    @ParameterizedTest
    @ValueSource(longs = {0L, -1L})
    void rejectsNonPositiveSize(long size) {
        S3Utils utils = new S3Utils(mock(S3Presigner.class), mock(S3Client.class));
        assertEquals(ErrorCode.INVALID_IMAGE_FORMAT, assertThrows(BusinessException.class,
                () -> utils.createUploadUrl("a.png", "image/png", "d", size)).getErrorCode());
    }

    @Test void rejectsNullSize() {
        S3Utils utils = new S3Utils(mock(S3Presigner.class), mock(S3Client.class));
        assertEquals(ErrorCode.INVALID_IMAGE_FORMAT, assertThrows(BusinessException.class,
                () -> utils.createUploadUrl("a.png", "image/png", "d", null)).getErrorCode());
    }

    @Test void rejectsOversized() {
        S3Utils utils = new S3Utils(mock(S3Presigner.class), mock(S3Client.class));
        assertEquals(ErrorCode.IMAGE_SIZE_EXCEEDED, assertThrows(BusinessException.class,
                () -> utils.createUploadUrl("a.png", "image/png", "d", 5242881L)).getErrorCode());
    }

    @Test void validatesFileSize() throws Exception {
        var validator = Validation.buildDefaultValidatorFactory().getValidator();
        for (Long size : new Long[]{1L, 5242880L}) assertTrue(violations(size, validator).isEmpty());
        for (Long size : new Long[]{null, 0L, 5242881L}) assertFalse(violations(size, validator).isEmpty());
    }

    private static java.util.Set<?> violations(Long size, jakarta.validation.Validator validator) throws Exception {
        CertificationPresignRequestDto dto = new CertificationPresignRequestDto();
        Field field = CertificationPresignRequestDto.class.getDeclaredField("fileSize"); field.setAccessible(true); field.set(dto, size);
        return validator.validateProperty(dto, "fileSize");
    }
    private static void set(Object target, String name, Object value) { try { Field f = S3Utils.class.getDeclaredField(name); f.setAccessible(true); f.set(target, value); } catch (Exception e) { throw new RuntimeException(e); } }
}
