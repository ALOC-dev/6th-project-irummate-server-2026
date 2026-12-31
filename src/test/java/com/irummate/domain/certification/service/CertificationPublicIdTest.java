package com.irummate.domain.certification.service;

import com.irummate.domain.admin.service.AdminCertificationService;
import com.irummate.domain.admin.dto.AdminCertificationApproveRequestDto;
import com.irummate.domain.admin.dto.AdminCertificationRejectRequestDto;
import com.irummate.domain.certification.dto.CertificationRequestDto;
import com.irummate.domain.certification.entity.Certification;
import com.irummate.domain.certification.entity.CertificationStatus;
import com.irummate.domain.certification.repository.CertificationRepository;
import com.irummate.domain.notification.entity.NotificationCategory;
import com.irummate.domain.notification.service.NotificationEvent;
import com.irummate.domain.notification.service.NotificationService;
import com.irummate.domain.user.entity.Users;
import com.irummate.domain.user.repository.UserDetailsRepository;
import com.irummate.domain.user.repository.UsersRepository;
import com.irummate.global.exception.BusinessException;
import com.irummate.global.exception.ErrorCode;
import com.irummate.global.s3.S3Utils;
import com.irummate.global.util.HashIdsUtils;
import com.irummate.global.util.SemesterUtils;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Query;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionSynchronizationUtils;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.*;

class CertificationPublicIdTest {
    private final CertificationRepository repository = mock(CertificationRepository.class);
    private final UsersRepository usersRepository = mock(UsersRepository.class);
    private final UserDetailsRepository userDetailsRepository = mock(UserDetailsRepository.class);
    private final S3Utils s3Utils = mock(S3Utils.class);
    private final NotificationService notifications = mock(NotificationService.class);
    private final HashIdsUtils hashIdsUtils = new HashIdsUtils("certification-test", "8");
    private final CertificationService service = new CertificationService(
            repository, usersRepository, userDetailsRepository, hashIdsUtils, s3Utils,
            Clock.system(ZoneId.of("Asia/Seoul")));
    private final AdminCertificationService adminService = new AdminCertificationService(
            repository, hashIdsUtils, s3Utils, usersRepository, null, notifications);
    private final Users user = Users.builder().oauthId("certification-test").nickname("사용자").build();
    private final String semester = SemesterUtils.currentSemester();
    private final String imageKey = "certifications/" + semester + "/7/new.png";

    @BeforeEach
    void setUp() {
        var consent = mock(com.irummate.domain.privacy.service.PrivacyConsentService.class);
        ReflectionTestUtils.setField(service, "consentService", consent);
        ReflectionTestUtils.setField(adminService, "consentService", consent);
        ReflectionTestUtils.setField(adminService, "effects", mock(com.irummate.domain.privacy.service.ConsentEffects.class));
        ReflectionTestUtils.setField(user, "id", 7L);
        when(usersRepository.findById(7L)).thenReturn(Optional.of(user));
        when(usersRepository.findByIdForUpdate(7L)).thenReturn(Optional.of(user));
        when(userDetailsRepository.existsById(7L)).thenReturn(true);
        EntityManager entityManager = mock(EntityManager.class);
        when(entityManager.createNativeQuery("SET LOCAL lock_timeout = '1500ms'"))
                .thenReturn(mock(Query.class));
        when(entityManager.createNativeQuery(contains("update certification_image_cleanup")))
                .thenReturn(mock(Query.class, RETURNS_SELF));
        ReflectionTestUtils.setField(service, "entityManager", entityManager);
    }

    @Test
    void creationReturnsSavedPublicUuid() {
        Certification saved = certification(CertificationStatus.PENDING);
        when(repository.saveAndFlush(any(Certification.class))).thenReturn(saved);

        var response = service.createCertification(7L, request());

        assertThat(response.getCertificationId()).isEqualTo(saved.getPublicId());
        assertThat(response.getUserId()).isEqualTo(hashIdsUtils.encode(7L));
    }

    @Test
    void resubmissionKeepsExistingPublicUuid() {
        Certification existing = certification(CertificationStatus.REJECTED);
        UUID originalId = existing.getPublicId();
        when(repository.findByUser_IdAndSemester(7L, semester)).thenReturn(Optional.of(existing));

        var response = service.createCertification(7L, request());

        assertThat(response.getCertificationId()).isEqualTo(originalId);
        assertThat(existing.getCertificationStatus()).isEqualTo(CertificationStatus.PENDING);
        verify(repository, never()).saveAndFlush(any());
        verify(s3Utils, never()).delete(anyString());
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void previousImageIsDeletedOnlyAfterCommit(boolean committed) {
        Certification existing = certification(CertificationStatus.REJECTED);
        String oldKey = "certifications/" + semester + "/7/old.png";
        ReflectionTestUtils.setField(existing, "imageKey", oldKey);
        when(repository.findByUser_IdAndSemester(7L, semester)).thenReturn(Optional.of(existing));

        TransactionSynchronizationManager.initSynchronization();
        try {
            service.createCertification(7L, request());
            verify(repository).flush();
            verify(s3Utils, never()).delete(anyString());
            assertThat(TransactionSynchronizationManager.getSynchronizations()).hasSize(1);

            if (committed) {
                TransactionSynchronizationUtils.triggerAfterCommit();
                verify(s3Utils).delete(oldKey);
                verify(s3Utils, never()).delete(imageKey);
            } else {
                TransactionSynchronizationUtils.triggerAfterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK);
                verify(s3Utils, never()).delete(anyString());
            }
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    void previousImageDeletionFailureDoesNotEscapeAfterCommit() {
        Certification existing = certification(CertificationStatus.REJECTED);
        String oldKey = "certifications/" + semester + "/7/old.png";
        ReflectionTestUtils.setField(existing, "imageKey", oldKey);
        when(repository.findByUser_IdAndSemester(7L, semester)).thenReturn(Optional.of(existing));
        doThrow(new IllegalStateException("S3 unavailable")).when(s3Utils).delete(oldKey);

        TransactionSynchronizationManager.initSynchronization();
        try {
            service.createCertification(7L, request());
            verify(s3Utils, never()).delete(anyString());
            TransactionSynchronizationUtils.triggerAfterCommit();
            verify(s3Utils).delete(oldKey);
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    void currentSemesterStatusReturnsPublicUuid() {
        Certification certification = certification(CertificationStatus.PENDING);
        when(repository.findByUser_IdAndSemester(7L, semester)).thenReturn(Optional.of(certification));

        assertThat(service.getLatestCertificationStatus(7L).getCertificationId())
                .isEqualTo(certification.getPublicId());
    }

    @Test
    void adminDetailLooksUpPublicUuidInsteadOfPrimaryKey() {
        Certification certification = certification(CertificationStatus.PENDING);
        when(repository.findByPublicId(certification.getPublicId())).thenReturn(Optional.of(certification));
        when(s3Utils.createDownloadUrl(certification.getImageKey())).thenReturn("https://example.com/image");

        var response = adminService.getCertification(certification.getPublicId());

        assertThat(response.getCertificationId()).isEqualTo(certification.getPublicId());
        assertThat(response.getImageUrl()).isEqualTo("https://example.com/image");
        verify(repository, never()).findById(anyLong());
    }

    @Test
    void missingPublicUuidThrowsCertificationNotFound() {
        BusinessException exception = assertThrows(BusinessException.class,
                () -> adminService.getCertification(UUID.randomUUID()));

        assertThat(exception.getErrorCode()).isEqualTo(ErrorCode.CERTIFICATION_NOT_FOUND);
    }

    @Test
    void adminListReturnsPublicUuid() {
        Certification certification = certification(CertificationStatus.PENDING);
        var page = PageRequest.of(1, 1);
        when(repository.findAdminCertifications(CertificationStatus.PENDING, semester, page))
                .thenReturn(new PageImpl<>(List.of(certification), page, 3));

        var response = adminService.getCertifications(CertificationStatus.PENDING, semester, 1, 1);

        assertThat(response.certifications()).singleElement().satisfies(item -> {
            assertThat(item.getCertificationId()).isEqualTo(certification.getPublicId());
            assertThat(item.getUserId()).isEqualTo(hashIdsUtils.encode(user.getId()));
            assertThat(item.getImageUrl()).isNull();
        });
        assertThat(response.page()).isEqualTo(1);
        assertThat(response.size()).isEqualTo(1);
        assertThat(response.totalElements()).isEqualTo(3);
        assertThat(response.totalPages()).isEqualTo(3);
        assertThat(response.hasNext()).isTrue();
        verifyNoInteractions(s3Utils);
    }

    @Test
    void veryHighPageReturnsTotalsWithoutPassingOverflowedOffsetToJpa() {
        when(repository.countAdminCertifications(null, semester)).thenReturn(3L);

        var response = adminService.getCertifications(null, semester, Integer.MAX_VALUE, 100);

        assertThat(response.certifications()).isEmpty();
        assertThat(response.totalElements()).isEqualTo(3);
        assertThat(response.totalPages()).isEqualTo(1);
        assertThat(response.hasNext()).isFalse();
        verify(repository).countAdminCertifications(null, semester);
        verifyNoMoreInteractions(repository);
    }

    @ParameterizedTest
    @ValueSource(strings = {"2025-2", "2026-1", "2027-1"})
    void approvalRejectsRequestsOutsideCurrentSemester(String requestedSemester) {
        Certification certification = certification(CertificationStatus.PENDING);
        ReflectionTestUtils.setField(certification, "semester", requestedSemester);
        when(repository.findByPublicId(certification.getPublicId())).thenReturn(Optional.of(certification));

        try (var semesters = mockStatic(SemesterUtils.class)) {
            semesters.when(SemesterUtils::currentSemester).thenReturn("2026-2");

            BusinessException exception = assertThrows(BusinessException.class,
                    () -> adminService.approveCertification(2L, certification.getPublicId(), approvalRequest(0L)));

            assertThat(exception.getErrorCode()).isEqualTo(ErrorCode.CERTIFICATION_SEMESTER_MISMATCH);
            assertThat(certification.getCertificationStatus()).isEqualTo(CertificationStatus.PENDING);
            assertThat(certification.getReviewedBy()).isNull();
            assertThat(certification.getExpiresAt()).isNull();
            verify(usersRepository, never()).findById(2L);
        }
    }

    @ParameterizedTest
    @CsvSource({
            "2026-1,2026-06-30T23:59:59",
            "2026-2,2026-12-31T23:59:59",
            "2027-1,2027-06-30T23:59:59"
    })
    void approvalUsesCurrentRequestSemesterForExpiration(String currentSemester, LocalDateTime expectedExpiration) {
        Certification certification = certification(CertificationStatus.PENDING);
        ReflectionTestUtils.setField(certification, "semester", currentSemester);
        when(repository.findByPublicId(certification.getPublicId())).thenReturn(Optional.of(certification));
        Users admin = Users.builder().oauthId("admin").nickname("관리자").build();
        when(usersRepository.findById(2L)).thenReturn(Optional.of(admin));

        try (var semesters = mockStatic(SemesterUtils.class)) {
            semesters.when(SemesterUtils::currentSemester).thenReturn(currentSemester);

            var response = adminService.approveCertification(2L, certification.getPublicId(), approvalRequest(0L));

            assertThat(response.getCertificationId()).isEqualTo(certification.getPublicId());
            assertThat(certification.getCertificationStatus()).isEqualTo(CertificationStatus.APPROVED);
            assertThat(certification.getReviewedBy()).isSameAs(admin);
            assertThat(certification.getReviewedAt()).isNotNull().isEqualTo(response.getReviewedAt());
            assertThat(certification.getExpiresAt()).isEqualTo(expectedExpiration);
            semesters.verify(SemesterUtils::currentSemester, times(1));
            verify(repository).flush();
            verify(notifications).publish(argThat(event ->
                    event.category() == NotificationCategory.CERTIFICATION
                            && event.type().equals("CERTIFICATION_APPROVED")
                            && event.targetId().equals(certification.getPublicId().toString())), eq(List.of(7L)));
            verifyNoInteractions(s3Utils);
        }
    }

    @Test
    void rejectionRecordsReviewerTimeAndReasonWithoutSigningImage() {
        Certification certification = certification(CertificationStatus.PENDING);
        when(repository.findByPublicId(certification.getPublicId())).thenReturn(Optional.of(certification));
        Users admin = Users.builder().oauthId("admin").nickname("관리자").build();
        when(usersRepository.findById(2L)).thenReturn(Optional.of(admin));
        String comment = "가".repeat(500);
        doAnswer(invocation -> {
            ReflectionTestUtils.setField(certification, "version", 1L);
            return null;
        }).when(repository).flush();

        var response = adminService.rejectCertification(2L, certification.getPublicId(), rejectionRequest(0L, comment));

        assertThat(response.getStatus()).isEqualTo("REJECTED");
        assertThat(response.getAdminComment()).isEqualTo(comment);
        assertThat(certification.getReviewedBy()).isSameAs(admin);
        assertThat(certification.getReviewedAt()).isNotNull().isEqualTo(response.getReviewedAt());
        assertThat(certification.getExpiresAt()).isNull();
        verify(repository).flush();
        String publicId = certification.getPublicId().toString();
        verify(notifications).publish(new NotificationEvent(NotificationCategory.CERTIFICATION,
                "CERTIFICATION_REJECTED", publicId + ":1", "기숙사 인증 결과",
                "기숙사 인증이 반려됐어요. 앱에서 사유를 확인해 주세요.", "CERTIFICATION", publicId), List.of(7L));
        verifyNoInteractions(s3Utils);
    }

    @ParameterizedTest
    @EnumSource(value = CertificationStatus.class, names = {"APPROVED", "REJECTED", "EXPIRED"})
    void processedCertificationCannotBeApprovedOrRejected(CertificationStatus status) {
        Certification certification = certification(status);
        ReflectionTestUtils.setField(certification, "version", 1L);
        when(repository.findByPublicId(certification.getPublicId())).thenReturn(Optional.of(certification));

        var approval = assertThrows(BusinessException.class,
                () -> adminService.approveCertification(2L, certification.getPublicId(), approvalRequest(0L)));
        var rejection = assertThrows(BusinessException.class,
                () -> adminService.rejectCertification(2L, certification.getPublicId(), rejectionRequest(0L, "사유")));

        assertThat(approval.getErrorCode()).isEqualTo(ErrorCode.CERTIFICATION_ALREADY_PROCESSED);
        assertThat(rejection.getErrorCode()).isEqualTo(ErrorCode.CERTIFICATION_ALREADY_PROCESSED);
        assertThat(certification.getCertificationStatus()).isEqualTo(status);
        verifyNoInteractions(notifications);
        verify(repository, never()).flush();
        verify(usersRepository, never()).findById(2L);
    }

    @ParameterizedTest
    @ValueSource(ints = {-1, Integer.MIN_VALUE})
    void negativeAdminPageIsRejectedBeforeQuery(int page) {
        BusinessException exception = assertThrows(BusinessException.class,
                () -> adminService.getCertifications(null, null, page, 15));

        assertThat(exception.getErrorCode()).isEqualTo(ErrorCode.INVALID_INPUT);
        verifyNoInteractions(repository);
    }

    @Test
    void staleReviewVersionCannotApproveResubmittedCertification() {
        Certification certification = certification(CertificationStatus.PENDING);
        ReflectionTestUtils.setField(certification, "version", 2L);
        when(repository.findByPublicId(certification.getPublicId())).thenReturn(Optional.of(certification));

        BusinessException exception = assertThrows(BusinessException.class,
                () -> adminService.approveCertification(2L, certification.getPublicId(), approvalRequest(0L)));

        assertThat(exception.getErrorCode()).isEqualTo(ErrorCode.UPDATE_CONFLICT);
        assertThat(certification.getCertificationStatus()).isEqualTo(CertificationStatus.PENDING);
        verify(repository, never()).flush();
        verify(usersRepository, never()).findById(2L);
    }

    @Test
    void staleReviewVersionCannotRejectResubmittedCertification() {
        Certification certification = certification(CertificationStatus.PENDING);
        ReflectionTestUtils.setField(certification, "version", 2L);
        when(repository.findByPublicId(certification.getPublicId())).thenReturn(Optional.of(certification));
        AdminCertificationRejectRequestDto request = rejectionRequest(0L, "다시 제출해주세요.");

        BusinessException exception = assertThrows(BusinessException.class,
                () -> adminService.rejectCertification(2L, certification.getPublicId(), request));

        assertThat(exception.getErrorCode()).isEqualTo(ErrorCode.UPDATE_CONFLICT);
        assertThat(certification.getCertificationStatus()).isEqualTo(CertificationStatus.PENDING);
        verify(repository, never()).flush();
    }

    private AdminCertificationApproveRequestDto approvalRequest(Long version) {
        AdminCertificationApproveRequestDto request = new AdminCertificationApproveRequestDto();
        ReflectionTestUtils.setField(request, "expectedVersion", version);
        return request;
    }

    private AdminCertificationRejectRequestDto rejectionRequest(Long version, String comment) {
        AdminCertificationRejectRequestDto request = new AdminCertificationRejectRequestDto();
        ReflectionTestUtils.setField(request, "expectedVersion", version);
        ReflectionTestUtils.setField(request, "adminComment", comment);
        return request;
    }

    private CertificationRequestDto request() {
        CertificationRequestDto request = new CertificationRequestDto();
        ReflectionTestUtils.setField(request, "imageKey", imageKey);
        return request;
    }

    private Certification certification(CertificationStatus status) {
        Certification certification = Certification.builder()
                .user(user).semester(semester).imageKey(imageKey).certificationStatus(status).build();
        ReflectionTestUtils.setField(certification, "id", 99L);
        ReflectionTestUtils.setField(certification, "version", 0L);
        ReflectionTestUtils.setField(certification, "publicId", UUID.randomUUID());
        return certification;
    }
}
