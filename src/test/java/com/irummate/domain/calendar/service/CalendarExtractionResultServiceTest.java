package com.irummate.domain.calendar.service;

import com.irummate.domain.calendar.dto.CalendarExtractionOutput;
import com.irummate.domain.calendar.dto.CalendarExtractionOutput.Candidate;
import com.irummate.domain.calendar.entity.CalendarEvent;
import com.irummate.domain.calendar.entity.CalendarEvent.Category;
import com.irummate.domain.calendar.entity.CalendarEvent.SourceType;
import com.irummate.domain.calendar.entity.CalendarExtractionJob.Status;
import com.irummate.domain.calendar.repository.CalendarEventRepository;
import com.irummate.domain.calendar.repository.CalendarExtractionJobRepository;
import com.irummate.domain.calendar.repository.CalendarExtractionJobRepository.ClaimedJob;
import com.irummate.domain.calendar.repository.CalendarExtractionJobRepository.PreviousResult;
import com.irummate.domain.calendar.repository.CalendarExtractionJobRepository.ReviewRow;
import com.irummate.domain.notice.entity.DormitoryNotice;
import com.irummate.domain.notice.repository.NoticeRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class CalendarExtractionResultServiceTest {
    private static final String BODY = "신청 11월 16일\n발표 11월 20일\n납부 일정은 추후 공지";
    private static final LocalDate PUBLISHED = LocalDate.of(2026, 11, 15);
    private static final Instant NOW = Instant.parse("2026-11-15T00:00:00Z");

    private final CalendarExtractionJobRepository jobs = mock(CalendarExtractionJobRepository.class);
    private final CalendarEventRepository events = mock(CalendarEventRepository.class);
    private final NoticeRepository notices = mock(NoticeRepository.class);
    private final DormitoryNotice notice = mock(DormitoryNotice.class);
    private final JsonMapper json = JsonMapper.builder().build();
    private final CalendarExtractionResultService service = new CalendarExtractionResultService(
            jobs, events, notices, json, Clock.fixed(NOW, ZoneOffset.UTC));
    private final ClaimedJob job = new ClaimedJob(1L, 2L, 1, 1, 1, "공지",
            PUBLISHED, "external", UUID.randomUUID());

    @BeforeEach
    void setUp() {
        when(notices.lockById(job.noticeId())).thenReturn(Optional.of(notice));
        when(notice.getBodyVersion()).thenReturn(job.bodyVersion());
        when(jobs.findPreviousResult(job)).thenReturn(Optional.empty());
        when(jobs.finish(eq(job), any(Status.class), anyString(), nullable(String.class), eq(0)))
                .thenReturn(true);
    }

    @Test
    void registersValidCandidatesEvenWhenAnotherCandidateNeedsReview() {
        service.complete(job, output(ambiguous(), application(), announcement()), BODY);

        var registered = savedEvents();
        assertThat(registered).extracting(event -> event.getDetails().title())
                .containsExactly("신청", "발표");
        assertThat(registered).allSatisfy(event -> {
            assertThat(event.getSourceType()).isEqualTo(SourceType.AI);
            assertThat(event.getNotice()).isSameAs(notice);
        });
        String payload = finished(Status.REVIEW_REQUIRED, "AMBIGUOUS_EVENT");
        assertThat(json.readTree(payload).size()).isEqualTo(3);

        JsonNode pending = review(payload, "AMBIGUOUS_EVENT");
        assertThat(pending.size()).isEqualTo(1);
        assertThat(pending.get(0).path("title").asText()).isEqualTo("납부");
        assertThat(pending.get(0).path("reviewReason").asText()).isEqualTo("날짜 미정");
        assertThat(pending.get(0).has("_validation")).isFalse();
    }

    @Test
    void duplicateDoesNotPreventOtherCandidatesFromBeingRegistered() {
        Candidate existing = application();
        var details = CalendarCandidateValidator.validate(existing, PUBLISHED, BODY).orElseThrow();
        var stored = new CalendarEvent(SourceType.MANUAL, notice, details, NOW);
        when(events.findDuplicateCandidates(details.category(), details.startAt(), job.noticeId()))
                .thenReturn(List.of(stored));

        service.complete(job, output(existing, ambiguous(), announcement()), BODY);

        assertThat(savedEvents()).extracting(event -> event.getDetails().title()).containsExactly("발표");
        String payload = finished(Status.REVIEW_REQUIRED, "POSSIBLE_DUPLICATE");
        JsonNode pending = review(payload, "POSSIBLE_DUPLICATE");
        assertThat(pending.size()).isEqualTo(2);
        assertThat(pending.get(0).path("title").asText()).isEqualTo("신청");
        assertThat(pending.get(0).path("reviewReason").asText()).contains("중복");
        assertThat(pending.get(1).path("reviewReason").asText()).isEqualTo("날짜 미정");
    }

    @Test
    void registersIdenticalCandidatesOnlyOnceAndCompletesJob() {
        service.complete(job, output(application(), announcement(), application()), BODY);

        assertThat(savedEvents()).hasSize(2);
        String payload = finished(Status.COMPLETED, null);
        assertThat(json.readTree(payload).size()).isEqualTo(3);
    }

    @Test
    void leavesAllInvalidCandidatesForManualReview() {
        service.complete(job, output(ambiguous()), BODY);

        verify(events, never()).saveAll(any());
        assertThat(review(finished(Status.REVIEW_REQUIRED, "AMBIGUOUS_EVENT"), "AMBIGUOUS_EVENT").size())
                .isEqualTo(1);
    }

    @Test
    void completesJobWithoutCreatingEventsWhenNoSchedulesWereExtracted() {
        service.complete(job, output(), BODY);

        verifyNoInteractions(events);
        assertThat(json.readTree(finished(Status.COMPLETED, null)).size()).isZero();
    }

    @Test
    void doesNotInsertEventsWhenJobLeaseWasLost() {
        when(jobs.finish(eq(job), any(Status.class), anyString(), nullable(String.class), eq(0)))
                .thenReturn(false);

        service.complete(job, output(application(), ambiguous()), BODY);

        verify(events, never()).saveAll(any());
    }

    @Test
    void supersededNoticeDoesNotRegisterEvents() {
        when(notice.getBodyVersion()).thenReturn(job.bodyVersion() + 1);

        service.complete(job, output(application()), BODY);

        verify(jobs).finish(job, Status.SUPERSEDED, null, null, 0);
        verifyNoInteractions(events);
    }

    @Test
    void unchangedExtractionKeepsOnlyPreviouslyUnresolvedCandidates() {
        var output = output(application(), ambiguous());
        service.complete(job, output, BODY);
        String payload = finished(Status.REVIEW_REQUIRED, "AMBIGUOUS_EVENT");
        clearInvocations(jobs, events);
        when(jobs.findPreviousResult(job)).thenReturn(Optional.of(
                new PreviousResult(Status.REVIEW_REQUIRED, payload, "AMBIGUOUS_EVENT")));

        service.complete(job, output, BODY);

        verifyNoInteractions(events);
        verify(jobs).finish(job, Status.REVIEW_REQUIRED, payload, "AMBIGUOUS_EVENT", 0);
        assertThat(review(payload, "AMBIGUOUS_EVENT").size()).isEqualTo(1);
    }

    @Test
    void changedNoticeRemainsUnderManualReviewWithoutOverwritingExistingEvents() {
        String prior = json.writeValueAsString(output(application()).schedules);
        when(jobs.findPreviousResult(job)).thenReturn(Optional.of(
                new PreviousResult(Status.COMPLETED, prior, null)));

        service.complete(job, output(application(), announcement()), BODY);

        verifyNoInteractions(events);
        String payload = finished(Status.REVIEW_REQUIRED, "NOTICE_CHANGED");
        assertThat(review(payload, "NOTICE_CHANGED").size()).isEqualTo(2);
    }

    @Test
    void legacyReviewPayloadRetainsEveryCandidateAndApiShape() {
        String legacy = json.writeValueAsString(output(application(), ambiguous()).schedules);

        JsonNode pending = review(legacy, "AMBIGUOUS_EVENT");

        assertThat(pending).isEqualTo(json.readTree(legacy));
    }

    @Test
    void manualReviewCompletionDoesNotCreateAnotherEvent() {
        when(jobs.resolveReview(job.id())).thenReturn(true);

        service.resolveReview(job.id());

        verify(jobs).resolveReview(job.id());
        verifyNoInteractions(events);
    }

    private List<CalendarEvent> savedEvents() {
        ArgumentCaptor<List<CalendarEvent>> rows = ArgumentCaptor.forClass(List.class);
        verify(events).saveAll(rows.capture());
        return rows.getValue();
    }

    private String finished(Status status, String reason) {
        var payload = ArgumentCaptor.forClass(String.class);
        verify(jobs).finish(eq(job), eq(status), payload.capture(), eq(reason), eq(0));
        return payload.getValue();
    }

    private JsonNode review(String payload, String reason) {
        when(jobs.findReviews(0)).thenReturn(List.of(new ReviewRow(job.id(), job.noticeId(),
                job.bodyVersion(), "공지", "https://example.org", payload, reason)));
        var results = service.findReviews(0);
        assertThat(results).hasSize(1);
        assertThat(results.getFirst().reason()).isEqualTo(reason);
        return results.getFirst().schedules();
    }

    private static CalendarExtractionOutput output(Candidate... candidates) {
        var output = new CalendarExtractionOutput();
        output.schedules = List.of(candidates);
        return output;
    }

    private static Candidate application() {
        return candidate("신청", Category.APPLICATION, "신청 11월 16일", "2026-11-16");
    }

    private static Candidate announcement() {
        return candidate("발표", Category.RESULT, "발표 11월 20일", "2026-11-20");
    }

    private static Candidate ambiguous() {
        var candidate = candidate("납부", Category.PAYMENT, "납부 일정은 추후 공지", null);
        candidate.reviewReason = Optional.of("날짜 미정");
        return candidate;
    }

    private static Candidate candidate(String title, Category category, String evidence, String date) {
        var candidate = new Candidate();
        candidate.title = title;
        candidate.category = category;
        candidate.evidence = evidence;
        candidate.startDate = Optional.ofNullable(date);
        candidate.startTime = Optional.empty();
        candidate.endDate = Optional.empty();
        candidate.endTime = Optional.empty();
        candidate.audience = Optional.empty();
        candidate.reviewReason = Optional.empty();
        return candidate;
    }
}
