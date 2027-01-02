package com.irummate.domain.recruitment.scheduler;

import com.irummate.global.logging.Operations;
import com.irummate.domain.recruitment.service.RecruitmentLifecycleService;
import lombok.RequiredArgsConstructor;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

@Component
@RequiredArgsConstructor
public class RecruitmentScheduler {

    private static final int MAX_REMINDER_BATCHES = 20;
    private static final long REMINDER_TIME_BUDGET_NANOS = TimeUnit.SECONDS.toNanos(10);

    private final RecruitmentLifecycleService recruitmentLifecycleService;

    @Scheduled(cron = "0 * * * * *", zone = "Asia/Seoul")
    public void endRecruitments(){
        try {
            int updatedCount = recruitmentLifecycleService.endRecruitments();
            Operations.batch("RECRUITMENT_END", updatedCount);
        } catch (RuntimeException e) {
            Operations.failure("RECRUITMENT_END", e);
        }
    }

    // 종료 작업과 별도 트랜잭션으로 처리해 한쪽 실패가 다른 작업을 막지 않도록 분리
    @Scheduled(cron = "0 * * * * *", zone = "Asia/Seoul")
    public void closeRecruitmentsByDeadline() {
        try {
            int updatedCount = recruitmentLifecycleService.closeRecruitmentsByDeadline();
            Operations.batch("RECRUITMENT_CLOSE", updatedCount);
        } catch (RuntimeException e) {
            Operations.failure("RECRUITMENT_CLOSE", e);
        }
        remindUpcomingActivities(System::nanoTime);
    }

    // 기존 1분 실행을 재사용하고 마감과 리마인드는 각각의 트랜잭션에서 처리
    void remindUpcomingActivities(LongSupplier nanoTime) {
        long startedAt = nanoTime.getAsLong();
        int remindedCount = 0;
        try {
            // 배치마다 별도 트랜잭션으로 알림과 처리 여부를 커밋한다.
            for (int batch = 0; batch < MAX_REMINDER_BATCHES; batch++) {
                int count = recruitmentLifecycleService.remindUpcomingActivities();
                remindedCount += count;
                if (count < RecruitmentLifecycleService.BATCH_SIZE) {
                    return;
                }
                // 진행 중인 배치를 중단하지 않고 다음 배치 실행 여부만 결정한다.
                if (nanoTime.getAsLong() - startedAt >= REMINDER_TIME_BUDGET_NANOS) {
                    Operations.limit("RECRUITMENT_REMINDER_TIMEOUT", remindedCount);
                    return;
                }
            }
            Operations.limit("RECRUITMENT_REMINDER_BATCHES", remindedCount);
        } catch (RuntimeException e) {
            Operations.failure("RECRUITMENT_REMINDER", e);
        } finally {
            Operations.batch("RECRUITMENT_REMINDER", remindedCount);
        }
    }
}
