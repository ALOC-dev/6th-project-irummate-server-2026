package com.irummate.domain.certification.service;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.irummate.domain.certification.dto.CertificationPresignRequestDto;
import com.irummate.domain.certification.dto.CertificationPresignResponseDto;
import com.irummate.domain.certification.entity.CertificationStatus;
import com.irummate.domain.certification.repository.CertificationRepository;
import com.irummate.domain.user.entity.UserStatus;
import com.irummate.domain.user.entity.Users;
import com.irummate.domain.user.repository.UserDetailsRepository;
import com.irummate.domain.user.repository.UsersRepository;
import com.irummate.global.exception.BusinessException;
import com.irummate.global.exception.ErrorCode;
import com.irummate.global.s3.PresignedUrlResponse;
import com.irummate.global.s3.S3Utils;
import com.irummate.global.util.SemesterUtils;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.convert.DurationStyle;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.*;
import java.util.ArrayDeque;
import java.util.Deque;

import static com.irummate.domain.privacy.entity.ConsentType.CERTIFICATION_COLLECTION;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class CertificationPresignService {
    @org.springframework.beans.factory.annotation.Autowired
    private org.springframework.jdbc.core.JdbcTemplate jdbc;

    @org.springframework.beans.factory.annotation.Autowired
    private com.irummate.domain.privacy.service.PrivacyConsentService consentService;

    private final S3Utils s3Utils;
    private final UsersRepository usersRepository;
    private final UserDetailsRepository userDetailsRepository;
    private final CertificationRepository certificationRepository;
    private final Clock clock;

    @Value("${certification.upload-url.rate-limit.window}")
    private String uploadRequestWindowValue;

    @Value("${certification.upload-url.rate-limit.max-requests}")
    private int maxUploadRequests;

    private Duration uploadRequestWindow;
    private Cache<Long, Deque<Instant>> uploadRequests;

    @PostConstruct
    private void initializeUploadRequestCache() {
        uploadRequestWindow =
                DurationStyle.detectAndParse(uploadRequestWindowValue);

        uploadRequests = Caffeine.newBuilder()
                .expireAfterAccess(uploadRequestWindow)
                .build();
    }

    @Transactional
    public CertificationPresignResponseDto createUploadUrl(Long userId, CertificationPresignRequestDto requestDto) {

        Users me = usersRepository.findByIdForUpdate(userId)
                .orElseThrow(()->new BusinessException(ErrorCode.USER_NOT_FOUND));

        if(me.getStatus() != UserStatus.ACTIVE){
            throw new BusinessException(ErrorCode.FORBIDDEN, "정상 계정만 업로드 URL을 발급할 수 있습니다.");
        }

        if(!userDetailsRepository.existsById(userId)){
            throw new BusinessException(ErrorCode.USER_DETAILS_REQUIRED);
        }

        String semester = SemesterUtils.currentSemester(clock);
        consentService.require(userId, CERTIFICATION_COLLECTION);
        ensureUploadUrlIssuable(userId, semester);

        checkAndRecordUploadRequest(userId);

        String dirName = "certifications/" + semester + "/" + userId;

        PresignedUrlResponse presignedUrlResponse = s3Utils.createUploadUrl(requestDto.getFileName(), requestDto.getContentType(), dirName, requestDto.getFileSize());

        jdbc.update("insert into certification_image_cleanup(image_key, due_at) values (?, now() + interval '7 days')",
                presignedUrlResponse.key());
        return CertificationPresignResponseDto.builder()
                .uploadUrl(presignedUrlResponse.presignedUrl())
                .imageKey(presignedUrlResponse.key())
                .semester(semester)
                .expiresAt(LocalDateTime.now(ZoneId.of("Asia/Seoul")).plusMinutes(5))
                .build();
    }

    private void ensureUploadUrlIssuable(Long userId, String semester) {
        certificationRepository.findByUser_IdAndSemester(userId, semester)
                .filter(certification -> certification.getCertificationStatus() != CertificationStatus.REJECTED)
                .filter(certification -> certification.getCertificationStatus() != CertificationStatus.EXPIRED)
                .ifPresent(certification -> {
                    throw new BusinessException(ErrorCode.CERTIFICATION_ALREADY_EXISTS);
                });
    }

    // 사용자별 최근 발급 요청을 검사하고 기록
    private void checkAndRecordUploadRequest(Long userId) {
        uploadRequests.asMap().compute(userId, (key, requests) -> {
            Deque<Instant> history = requests == null
                    ? new ArrayDeque<>()
                    : requests;

            Instant now = clock.instant();
            Instant cutoff = now.minus(uploadRequestWindow);

            // 제한 시간을 지난 기록 제거
            while (!history.isEmpty()
                    && !history.peekFirst().isAfter(cutoff)) {
                history.removeFirst();
            }

            if (history.size() >= maxUploadRequests) {
                throw new BusinessException(
                        ErrorCode.CERTIFICATION_UPLOAD_LIMIT_EXCEEDED
                );
            }

            history.addLast(now);
            return history;
        });
    }

}
