package com.irummate.domain.recruitment.scheduler;

import com.irummate.domain.recruitment.service.RecruitmentLifecycleService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.dao.PessimisticLockingFailureException;

import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

import static org.mockito.Mockito.*;

class RecruitmentSchedulerTest {
    private final RecruitmentLifecycleService lifecycle = mock(RecruitmentLifecycleService.class);
    private final RecruitmentScheduler scheduler = new RecruitmentScheduler(lifecycle);

    @Test
    void drainsMultipleBatchesInOneRun() {
        when(lifecycle.remindUpcomingActivities()).thenReturn(50, 50, 30);

        scheduler.remindUpcomingActivities(() -> 0L);

        verify(lifecycle, times(3)).remindUpcomingActivities();
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 49})
    void stopsWhenBatchIsNotFull(int count) {
        when(lifecycle.remindUpcomingActivities()).thenReturn(count);

        scheduler.remindUpcomingActivities(() -> 0L);

        verify(lifecycle).remindUpcomingActivities();
    }

    @Test
    void stopsAtBatchLimitEvenIfMoreWorkIsAvailable() {
        when(lifecycle.remindUpcomingActivities()).thenReturn(50);

        scheduler.remindUpcomingActivities(() -> 0L);

        verify(lifecycle, times(20)).remindUpcomingActivities();
    }

    @Test
    void stopsStartingNewBatchesWhenTimeBudgetIsExhausted() {
        LongSupplier nanoTime = mock(LongSupplier.class);
        when(nanoTime.getAsLong()).thenReturn(0L, TimeUnit.SECONDS.toNanos(9), TimeUnit.SECONDS.toNanos(10));
        when(lifecycle.remindUpcomingActivities()).thenReturn(50);

        scheduler.remindUpcomingActivities(nanoTime);

        verify(lifecycle, times(2)).remindUpcomingActivities();
    }

    @Test
    void abortsFailedBatchAndContinuesAtNextRun() {
        when(lifecycle.remindUpcomingActivities()).thenReturn(50)
                .thenThrow(new PessimisticLockingFailureException("locked"))
                .thenReturn(1);

        scheduler.remindUpcomingActivities(() -> 0L);
        verify(lifecycle, times(2)).remindUpcomingActivities();

        scheduler.remindUpcomingActivities(() -> 0L);
        verify(lifecycle, times(3)).remindUpcomingActivities();
    }

    @Test
    void closingFailureDoesNotPreventReminderProcessing() {
        when(lifecycle.closeRecruitmentsByDeadline()).thenThrow(new IllegalStateException("close failed"));
        when(lifecycle.remindUpcomingActivities()).thenReturn(0);

        scheduler.closeRecruitmentsByDeadline();

        verify(lifecycle).remindUpcomingActivities();
    }
}
