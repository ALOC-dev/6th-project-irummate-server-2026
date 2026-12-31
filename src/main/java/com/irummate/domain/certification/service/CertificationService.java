package com.irummate.domain.certification.service;

import com.irummate.domain.certification.dto.CertificationRequestDto;
import com.irummate.domain.certification.dto.CertificationResponseDto;
import com.irummate.domain.certification.dto.CertificationStatusResponseDto;
import com.irummate.domain.certification.entity.Certification;
import com.irummate.domain.certification.entity.CertificationStatus;
import com.irummate.domain.certification.repository.CertificationRepository;
import com.irummate.domain.user.entity.UserStatus;
import com.irummate.domain.user.entity.Users;
import com.irummate.domain.user.repository.UserDetailsRepository;
import com.irummate.domain.user.repository.UsersRepository;
import com.irummate.global.exception.BusinessException;
import com.irummate.global.exception.ErrorCode;
import com.irummate.global.s3.S3Utils;
import com.irummate.global.util.HashIdsUtils;
import com.irummate.global.util.SemesterUtils;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.Optional;

import static com.irummate.domain.privacy.entity.ConsentType.CERTIFICATION_COLLECTION;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
@Slf4j
public class CertificationService {
    @org.springframework.beans.factory.annotation.Autowired
    private com.irummate.domain.privacy.service.PrivacyConsentService consentService;

    private final CertificationRepository certificationRepository;
    private final UsersRepository usersRepository;
    private final UserDetailsRepository userDetailsRepository;
    private final HashIdsUtils hashIdsUtils;
    private final S3Utils s3Utils;
    private final Clock clock;

    @PersistenceContext
    private EntityManager entityManager;

    @Transactional
    public CertificationResponseDto createCertification(Long userId, CertificationRequestDto requestDto) {
        // 사용자 행 잠금 후 인증 기록을 조회해 최초 중복 생성 방지
        entityManager.createNativeQuery("SET LOCAL lock_timeout = '1500ms'").executeUpdate();
        Users user = usersRepository.findByIdForUpdate(userId)
                .orElseThrow(() -> new BusinessException(ErrorCode.USER_NOT_FOUND));

        validateCertificationEligibility(userId, user);
        consentService.require(userId, CERTIFICATION_COLLECTION);
        String semester = SemesterUtils.currentSemester(clock);

        Optional<Certification> existingCertification = certificationRepository.findByUser_IdAndSemester(userId, semester);
        validateCertificationSubmittable(existingCertification);

        validateImageKey(userId, semester, requestDto.getImageKey());
        validateUploadedImage(requestDto.getImageKey());
        entityManager.createNativeQuery("""
                update certification_image_cleanup set due_at = now() + interval '7 days'
                where image_key = :key and due_at > now()
                """).setParameter("key", requestDto.getImageKey()).executeUpdate();

        if (existingCertification.isPresent()) {
            Certification certification = existingCertification.get();
            String previousImageKey = certification.getImageKey();
            certification.resubmit(requestDto.getImageKey());
            // 동시 수정 충돌을 확인하고, 커밋 성공 후 이전 이미지 정리
            certificationRepository.flush();
            deletePreviousImageAfterCommit(previousImageKey, requestDto.getImageKey());

            return CertificationResponseDto.from(certification,
                    hashIdsUtils.encode(user.getId()),
                    certification.getPublicId());
        }

        Certification certification = Certification.builder()
                .user(user)
                .semester(semester)
                .imageKey(requestDto.getImageKey())
                .certificationStatus(CertificationStatus.PENDING)
                .build();

        Certification savedCertification = certificationRepository.saveAndFlush(certification);
        return CertificationResponseDto.from(savedCertification,
                hashIdsUtils.encode(user.getId()),
                savedCertification.getPublicId());
    }

    @Transactional
    public CertificationStatusResponseDto getLatestCertificationStatus(Long userId) {
        Users user = usersRepository.findById(userId)
                .orElseThrow(() -> new BusinessException(ErrorCode.USER_NOT_FOUND));

        // 현재 학기 기록이 없으면 미인증 상태로 응답
        Optional<Certification> currentCertification = certificationRepository
                .findByUser_IdAndSemester(userId, SemesterUtils.currentSemester(clock));
        if (currentCertification.isEmpty()) {
            return CertificationStatusResponseDto.none(hashIdsUtils.encode(user.getId()));
        }
        Certification certification = currentCertification.get();
        expireIfNecessary(certification);

        return CertificationStatusResponseDto.from(certification,
                hashIdsUtils.encode(user.getId()),
                certification.getPublicId());
    }

    private void validateCertificationEligibility(Long userId, Users user) {
        if (user.getStatus() != UserStatus.ACTIVE) {
            throw new BusinessException(ErrorCode.FORBIDDEN, "정상 계정만 인증 요청이 가능합니다.");
        }

        if (!userDetailsRepository.existsById(userId)) {
            throw new BusinessException(ErrorCode.USER_DETAILS_REQUIRED);
        }
    }

    private void expireIfNecessary(Certification certification) {
        if (certification.getCertificationStatus() == CertificationStatus.APPROVED
                && certification.getExpiresAt() != null
                && !certification.getExpiresAt().isAfter(LocalDateTime.now(clock))) {
            certification.expire();
        }
    }

    private void validateCertificationSubmittable(Optional<Certification> certification) {
        certification
                .filter(existingCertification -> existingCertification.getCertificationStatus() != CertificationStatus.REJECTED
                        && existingCertification.getCertificationStatus() != CertificationStatus.EXPIRED)
                .ifPresent(existingCertification -> {
                    throw new BusinessException(ErrorCode.CERTIFICATION_ALREADY_EXISTS);
                });
    }

    private void validateImageKey(Long userId, String semester, String imageKey) {
        String expectedPrefix = "certifications/" + semester + "/" + userId + "/";

        if (!imageKey.startsWith(expectedPrefix)) {
            throw new BusinessException(ErrorCode.BAD_REQUEST);
        }
    }

    private void validateUploadedImage(String imageKey) {
        try {
            s3Utils.validateUploadedImage(imageKey);
        } catch (BusinessException e) {
            try {
                s3Utils.delete(imageKey);
            } catch (Exception deleteException) {
                log.warn("Failed to delete invalid certification image: {}", deleteException.getClass().getSimpleName());
            }
            throw e;
        }
    }

    private void deletePreviousImageAfterCommit(String previousImageKey, String currentImageKey) {
        if (previousImageKey == null || previousImageKey.equals(currentImageKey)) {
            return;
        }

        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                try {
                    s3Utils.delete(previousImageKey);
                } catch (Exception e) {
                    log.warn("Failed to delete previous certification image: {}", e.getClass().getSimpleName());
                }
            }
        });
    }
}
