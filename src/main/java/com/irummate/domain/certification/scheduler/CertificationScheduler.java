package com.irummate.domain.certification.scheduler;

import com.irummate.global.logging.Operations;
import com.irummate.domain.certification.service.CertificationLifecycleService;
import lombok.RequiredArgsConstructor;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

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
        int completed = 0;
        for (String key : keys) {
            try {
                storage.delete(key);
                jdbc.update("""
                        update certifications set image_key = null, image_deleted_at = now(), version = version + 1,
                            certification_status = case when certification_status = 'PENDING' then 'EXPIRED' else certification_status end
                        where image_key = ?
                        """, key);
                jdbc.update("delete from certification_image_cleanup where image_key = ?", key);
                completed++;
            } catch (RuntimeException e) {
                Operations.failure("CERTIFICATION_IMAGE_RETRY", e);
            }
        }
        Operations.batch("CERTIFICATION_IMAGE_DELETE", completed);
    }

    @Scheduled(cron = "0 0 4 * * *", zone = "Asia/Seoul")
    public void purgeExpiredImages() {
        try {
            Operations.batch("CERTIFICATION_PURGE", certificationLifecycleService.purgeExpiredImages());
        } catch (Exception e) {
            Operations.failure("CERTIFICATION_PURGE", e);
        }
    }
}
