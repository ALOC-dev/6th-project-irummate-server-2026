package com.irummate.domain.calendar.scheduler;

import com.irummate.domain.calendar.dto.CalendarExtractionOutput;
import com.irummate.domain.calendar.entity.CalendarExtractionJob.Status;
import com.irummate.domain.calendar.repository.CalendarExtractionJobRepository;
import com.irummate.domain.calendar.repository.CalendarExtractionJobRepository.ClaimedJob;
import com.irummate.domain.calendar.service.CalendarEventExtractionService;
import com.irummate.domain.calendar.service.CalendarExtractionResultService;
import com.irummate.domain.notice.service.NoticeBodyFetcher;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

import java.time.LocalDate;
import java.util.Optional;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class CalendarExtractionSchedulerTest {
    private static final String BODY = "12월 1일 기숙사 신청";
    private final CalendarExtractionJobRepository jobs = mock(CalendarExtractionJobRepository.class);
    private final NoticeBodyFetcher noticeBodies = mock(NoticeBodyFetcher.class);
    private final CalendarEventExtractionService extraction = mock(CalendarEventExtractionService.class);
    private final CalendarExtractionResultService results = mock(CalendarExtractionResultService.class);
    private final ThreadPoolTaskScheduler worker = mock(ThreadPoolTaskScheduler.class);
    private final CalendarExtractionScheduler scheduler = new CalendarExtractionScheduler(jobs, noticeBodies, extraction, results, worker);

    @Test
    void queuesOneWakeupAndDrainsAllReadyJobsOffTheCallerThread() {
        var first = job(1);
        var second = job(2);
        var output = new CalendarExtractionOutput();
        when(jobs.claim(any(UUID.class))).thenReturn(Optional.of(first), Optional.of(second), Optional.empty());
        when(noticeBodies.fetch(anyString())).thenReturn(BODY);
        when(extraction.extract(first, BODY)).thenReturn(output);
        when(extraction.extract(second, BODY)).thenReturn(output);

        scheduler.requestDrain();
        scheduler.requestDrain();

        verifyNoInteractions(jobs, noticeBodies, extraction);
        var drain = ArgumentCaptor.forClass(Runnable.class);
        verify(worker).execute(drain.capture());

        drain.getValue().run();

        verify(results).complete(first, output, BODY);
        verify(results).complete(second, output, BODY);
        verify(jobs, times(3)).claim(any(UUID.class));
    }

    @Test
    void allowsAnotherWakeupWhileADrainIsRunning() {
        var first = job(1);
        var output = new CalendarExtractionOutput();
        when(jobs.claim(any(UUID.class))).thenReturn(Optional.of(first), Optional.empty());
        when(noticeBodies.fetch(first.externalId())).thenReturn(BODY);
        when(extraction.extract(first, BODY)).thenAnswer(call -> {
            scheduler.requestDrain();
            scheduler.requestDrain();
            return output;
        });

        scheduler.requestDrain();
        var drain = ArgumentCaptor.forClass(Runnable.class);
        verify(worker).execute(drain.capture());
        drain.getValue().run();

        verify(worker, times(2)).execute(any(Runnable.class));
        verify(results).complete(first, output, BODY);
    }

    @Test
    void retriesWhenTheNoticeBodyCouldNotBeFetched() {
        var first = job(1);
        when(jobs.claim(any(UUID.class))).thenReturn(Optional.of(first), Optional.empty());
        when(noticeBodies.fetch(first.externalId())).thenThrow(IllegalStateException.class);

        scheduler.requestDrain();
        var drain = ArgumentCaptor.forClass(Runnable.class);
        verify(worker).execute(drain.capture());
        drain.getValue().run();

        verify(jobs).finish(first, Status.PENDING, null, "EXTRACTION_FAILED", 30);
        verifyNoInteractions(extraction, results);
    }

    private static ClaimedJob job(long id) {
        return new ClaimedJob(id, id, 1, 1, 1, "기숙사 공지", LocalDate.of(2026, 11, 29),
                Long.toString(id), UUID.randomUUID());
    }
}
