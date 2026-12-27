package com.irummate.domain.certification.service;

import com.irummate.domain.certification.entity.CertificationStatus;
import com.irummate.domain.certification.repository.CertificationRepository;
import com.irummate.global.util.SemesterUtils;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageRequest;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import com.irummate.global.s3.S3Utils;
import java.time.Clock;
import java.time.LocalDateTime;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

@Service
@Slf4j
public class CertificationLifecycleService {

    private final CertificationRepository certificationRepository;
    private final S3Utils s3Utils; private final Clock clock; private final PlatformTransactionManager transactionManager; private final int imageRetentionDays;

    @Autowired
    public CertificationLifecycleService(CertificationRepository r, S3Utils s, Clock c, PlatformTransactionManager tm, @Value("${certification.image-retention-days:7}") int d) { certificationRepository=r; s3Utils=s; clock=c; transactionManager=tm; imageRetentionDays=d; }
    public CertificationLifecycleService(CertificationRepository r) { this(r, null, Clock.systemDefaultZone(), null, 7); }

    @Transactional
    public int expirePreviousSemesters() {
        return certificationRepository.expirePreviousSemesters(
                SemesterUtils.currentSemester(),
                List.of(
                        CertificationStatus.PENDING,
                        CertificationStatus.APPROVED
                ),
                CertificationStatus.EXPIRED
        );
    }

    public boolean purgeSingleImage(Long id, String key) {
        if (id == null || key == null || key.isBlank()) return false;
        s3Utils.delete(key);
        TransactionTemplate tx = new TransactionTemplate(transactionManager); tx.setPropagationBehaviorName("PROPAGATION_REQUIRES_NEW");
        Integer updated = tx.execute(status -> certificationRepository.clearImageKeyIfMatches(id, key, LocalDateTime.now(clock)));
        return updated != null && updated > 0;
    }

    public int purgeExpiredImages() {
        int count = 0; LocalDateTime cutoff = LocalDateTime.now(clock).minusDays(imageRetentionDays);
        for (var c : certificationRepository.findExpiredImageCandidates(cutoff, PageRequest.of(0, 50))) try { if (purgeSingleImage(c.getId(), c.getImageKey())) count++; } catch (Exception e) { log.warn("Failed to purge certification image. id={}", c.getId(), e); }
        return count;
    }
}
