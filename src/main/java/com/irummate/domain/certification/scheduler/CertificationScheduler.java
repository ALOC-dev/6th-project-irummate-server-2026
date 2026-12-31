package com.irummate.domain.certification.scheduler;

import com.irummate.domain.certification.service.CertificationLifecycleService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Slf4j
@Component
@RequiredArgsConstructor
public class CertificationScheduler {
    private final com.irummate.global.s3.S3Utils storage;

    private final org.springframework.jdbc.core.JdbcTemplate jdbc;

    private final CertificationLifecycleService certificationLifecycleService;

    @Scheduled(fixedDelay = 60000, initialDelay = 60000)
    public void cleanImages() {
        var keys = jdbc.queryForList("""
                select image_key from certification_image_cleanup where due_at <= now()
                order by due_at limit 100
                """, String.class);
        for (String key : keys) {
            try {
                storage.delete(key);
                jdbc.update("""
                        update certifications set image_key = null, image_deleted_at = now(), version = version + 1,
                            certification_status = case when certification_status = 'PENDING' then 'EXPIRED' else certification_status end
                        where image_key = ?
                        """, key);
                jdbc.update("delete from certification_image_cleanup where image_key = ?", key);
            } catch (RuntimeException e) {
                log.warn("인증 이미지 삭제 재시도 필요: {}", e.getClass().getSimpleName());
            }
        }
    }

    @Scheduled(cron = "0 0 4 * * *", zone = "Asia/Seoul")
    public void purgeExpiredImages() { try { log.info("Purged certification images: {}", certificationLifecycleService.purgeExpiredImages()); } catch (Exception e) { log.error("Certification image purge failed", e); } }
}
