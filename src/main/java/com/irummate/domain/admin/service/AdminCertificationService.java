package com.irummate.domain.admin.service;

import com.irummate.domain.admin.dto.AdminCertificationApproveRequestDto;
import com.irummate.domain.admin.dto.AdminCertificationPageResponseDto;
import com.irummate.domain.admin.dto.AdminCertificationRejectRequestDto;
import com.irummate.domain.admin.dto.AdminCertificationResponseDto;
import com.irummate.domain.certification.entity.Certification;
import com.irummate.domain.certification.entity.CertificationStatus;
import com.irummate.domain.certification.repository.CertificationRepository;
import com.irummate.domain.certification.service.CertificationLifecycleService;
import com.irummate.domain.notification.entity.NotificationCategory;
import com.irummate.domain.notification.service.NotificationEvent;
import com.irummate.domain.notification.service.NotificationService;
import com.irummate.domain.user.entity.Users;
import com.irummate.domain.user.repository.UsersRepository;
import com.irummate.global.exception.BusinessException;
import com.irummate.global.exception.ErrorCode;
import com.irummate.global.s3.S3Utils;
import com.irummate.global.util.HashIdsUtils;
import com.irummate.global.util.SemesterUtils;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;

import static com.irummate.domain.privacy.entity.ConsentType.CERTIFICATION_COLLECTION;

@Service
@RequiredArgsConstructor(onConstructor_ = @Autowired)
@Transactional(readOnly = true)
@Slf4j
public class AdminCertificationService {
    @org.springframework.beans.factory.annotation.Autowired
    private com.irummate.domain.privacy.service.ConsentEffects effects;

    @org.springframework.beans.factory.annotation.Autowired
    private com.irummate.domain.privacy.service.PrivacyConsentService consentService;

    private static final Pattern SEMESTER_FORMAT = Pattern.compile("[0-9]{4}-[12]");

    private final CertificationRepository certificationRepository;
    private final HashIdsUtils hashIdsUtils;
    private final S3Utils s3Utils;
    private final UsersRepository usersRepository;
    private final CertificationLifecycleService certificationLifecycleService;
    private final NotificationService notifications;

    public AdminCertificationService(CertificationRepository a, HashIdsUtils b, S3Utils c, UsersRepository d) {
        this(a, b, c, d, null, null);
    }

    public AdminCertificationPageResponseDto getCertifications(
            CertificationStatus status, String semester, int page, int size
    ) {
        if (page < 0 || size < 1 || size > 100) {
            throw new BusinessException(ErrorCode.INVALID_INPUT, "page는 0 이상, size는 1~100이어야 합니다.");
        }
        if (semester != null && !SEMESTER_FORMAT.matcher(semester).matches()) {
            throw new BusinessException(ErrorCode.INVALID_INPUT, "semester는 YYYY-1 또는 YYYY-2 형식이어야 합니다.");
        }

        var pageable = PageRequest.of(page, size);
        // JPA의 시작 위치는 int 범위로 제한된다.
        Page<Certification> certifications = pageable.getOffset() > Integer.MAX_VALUE
                ? new PageImpl<>(List.of(), pageable, certificationRepository.countAdminCertifications(status, semester))
                : certificationRepository.findAdminCertifications(status, semester, pageable);

        return new AdminCertificationPageResponseDto(
                certifications.getContent().stream().map(certification -> toResponse(certification, null)).toList(),
                page, size, certifications.getTotalElements(), certifications.getTotalPages(),
                ((long) page + 1) * size < certifications.getTotalElements()
        );
    }

    public AdminCertificationResponseDto getCertification(UUID certificationId) {
        Certification certification = getCertificationEntity(certificationId);
        if (certification.getImageKey() != null) consentService.require(certification.getUser().getId(), CERTIFICATION_COLLECTION);
        String imageUrl = certification.getImageKey() == null ? null : s3Utils.createDownloadUrl(certification.getImageKey());
        return toResponse(certification, imageUrl);
    }

    @Transactional
    public AdminCertificationResponseDto approveCertification(Long adminUserId, UUID certificationId, AdminCertificationApproveRequestDto requestDto) {
        Certification certification = getCertificationEntity(certificationId);
        ensurePending(certification);
        ensureReviewVersion(certification, requestDto.getExpectedVersion());
        ensureCurrentSemester(certification, SemesterUtils.currentSemester());
        Users admin = getAdmin(adminUserId);

        consentService.require(certification.getUser().getId(), CERTIFICATION_COLLECTION);
        certification.approve(admin, null, semesterExpiresAt(certification.getSemester()));
        return finishReview(certification, "CERTIFICATION_APPROVED", "기숙사 인증이 승인됐어요.");
    }

    @Transactional
    public AdminCertificationResponseDto rejectCertification(Long adminUserId, UUID certificationId, AdminCertificationRejectRequestDto requestDto) {
        Certification certification = getCertificationEntity(certificationId);
        ensurePending(certification);
        ensureReviewVersion(certification, requestDto.getExpectedVersion());
        Users admin = getAdmin(adminUserId);

        consentService.require(certification.getUser().getId(), CERTIFICATION_COLLECTION);
        certification.reject(admin, requestDto.getAdminComment());
        return finishReview(certification, "CERTIFICATION_REJECTED", "기숙사 인증이 반려됐어요. 앱에서 사유를 확인해 주세요.");
    }

    private AdminCertificationResponseDto finishReview(Certification certification, String type, String body) {
        // 재제출해도 공개 ID는 같으므로 심사 저장 후의 버전으로 각 회차를 구분한다.
        certificationRepository.flush();
        String publicId = certification.getPublicId().toString();
        var event = new NotificationEvent(NotificationCategory.CERTIFICATION, type,
                publicId + ":" + certification.getVersion(), "기숙사 인증 결과", body, "CERTIFICATION", publicId);
        notifications.publish(event, List.of(certification.getUser().getId()));
        effects.scheduleImageDeletion(certification.getImageKey());
        purgeImageAfterCommit(certification.getId(), certification.getImageKey());

        return toResponse(certification, null);
    }

    private void purgeImageAfterCommit(Long certificationId, String imageKey) {
        if (certificationLifecycleService == null || imageKey == null || imageKey.isBlank()
                || !TransactionSynchronizationManager.isSynchronizationActive()) return;
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCommit() {
                try { certificationLifecycleService.purgeSingleImage(certificationId, imageKey); }
                catch (Exception e) { log.warn("Failed to purge certification image after review. id={}", certificationId, e); }
            }
        });
    }

    // 공개 UUID로 인증 요청 조회
    private Certification getCertificationEntity(UUID certificationId) {
        return certificationRepository.findByPublicId(certificationId)
                .orElseThrow(() -> new BusinessException(ErrorCode.CERTIFICATION_NOT_FOUND));
    }

    // 재제출 등으로 심사 대상이 바뀌었으면 다시 조회 후 심사
    private void ensureReviewVersion(Certification certification, Long expectedVersion) {
        if (expectedVersion == null || !expectedVersion.equals(certification.getVersion())) {
            throw new BusinessException(ErrorCode.UPDATE_CONFLICT);
        }
    }

    private void ensurePending(Certification certification) {
        if (certification.getCertificationStatus() != CertificationStatus.PENDING) {
            throw new BusinessException(ErrorCode.CERTIFICATION_ALREADY_PROCESSED);
        }
    }

    // 지난 학기 요청은 스케줄러 처리 여부와 관계없이 승인 불가
    private void ensureCurrentSemester(Certification certification, String currentSemester) {
        if (!currentSemester.equals(certification.getSemester())) {
            throw new BusinessException(ErrorCode.CERTIFICATION_SEMESTER_MISMATCH);
        }
    }

    private Users getAdmin(Long adminUserId) {
        return usersRepository.findById(adminUserId)
                .orElseThrow(() -> new BusinessException(ErrorCode.USER_NOT_FOUND));
    }

    // 승인하는 날짜 대신 인증 기록의 학기를 기준으로 만료일 계산
    private LocalDateTime semesterExpiresAt(String semester) {
        String[] parts = semester.split("-");
        int year = Integer.parseInt(parts[0]);
        LocalDate end = "1".equals(parts[1])
                ? LocalDate.of(year, 6, 30)
                : LocalDate.of(year, 12, 31);
        return end.atTime(23, 59, 59);
    }

    private AdminCertificationResponseDto toResponse(Certification certification, String imageUrl) {
        return AdminCertificationResponseDto.from(
                certification,
                hashIdsUtils.encode(certification.getUser().getId()),
                imageUrl
        );
    }
}
