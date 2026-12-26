package com.irummate.domain.calendar.service;

import com.irummate.domain.calendar.dto.CalendarExtractionOutput;
import com.irummate.domain.calendar.entity.CalendarEvent;
import com.irummate.domain.calendar.entity.CalendarEvent.Details;
import com.irummate.domain.calendar.entity.CalendarEvent.SourceType;
import com.irummate.domain.calendar.entity.CalendarExtractionJob.Status;
import com.irummate.domain.calendar.repository.CalendarEventRepository;
import com.irummate.domain.calendar.repository.CalendarExtractionJobRepository;
import com.irummate.domain.calendar.repository.CalendarExtractionJobRepository.ClaimedJob;
import com.irummate.domain.notice.repository.NoticeRepository;
import com.irummate.global.exception.BusinessException;
import com.irummate.global.exception.ErrorCode;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import java.time.Clock;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;

@Service
@RequiredArgsConstructor
public class CalendarExtractionResultService {
    private static final int MAX_EVIDENCE_LENGTH = 600;
    private static final String VALIDATION_FIELD = "_validation";
    private static final String ACCEPTED = "ACCEPTED";
    private static final String AMBIGUOUS_EVENT = "AMBIGUOUS_EVENT";
    private static final String POSSIBLE_DUPLICATE = "POSSIBLE_DUPLICATE";

    private final CalendarExtractionJobRepository jobs;
    private final CalendarEventRepository events;
    private final NoticeRepository notices;
    private final ObjectMapper json;
    private final Clock clock;

    @Transactional
    public void complete(ClaimedJob job, CalendarExtractionOutput output, String body) {
        var notice = notices.lockById(job.noticeId()).orElseThrow();
        if (notice.getBodyVersion() != job.bodyVersion()) {
            jobs.finish(job, Status.SUPERSEDED, null, null, 0);
            return;
        }

        JsonNode result = json.valueToTree(output.schedules);
        for (JsonNode item : result) {
            if (item instanceof ObjectNode candidate) {
                String evidence = candidate.path("evidence").asText("");
                if (evidence.length() > MAX_EVIDENCE_LENGTH || evidence.equals(body) || !body.contains(evidence)) {
                    candidate.put("evidence", "");
                }
            }
        }
        var previous = jobs.findPreviousResult(job);
        if (previous.isPresent()) {
            var prior = previous.get();
            boolean unchanged = result.equals(extractedSchedules(json.readTree(prior.result())));
            boolean needsReview = !unchanged || prior.status() == Status.REVIEW_REQUIRED;
            // 수정된 공지는 기존 등록 일정과 충돌할 수 있으므로 기존처럼 수동 검토한다.
            // 추출 결과가 같으면 이전 후보별 검증 결과를 유지해 이미 등록한 일정을 다시 노출하지 않는다.
            String payload = unchanged ? prior.result() : json.writeValueAsString(result);
            String reason = needsReview
                    ? (unchanged && prior.reason() != null ? prior.reason() : "NOTICE_CHANGED")
                    : null;
            jobs.finish(job, needsReview ? Status.REVIEW_REQUIRED : Status.COMPLETED, payload, reason, 0);
            return;
        }

        var newEvents = new LinkedHashSet<Details>();
        String reviewReason = null;
        for (int i = 0; i < output.schedules.size(); i++) {
            var candidate = output.schedules.get(i);
            var details = CalendarCandidateValidator.validate(candidate, job.publishedAt(), body);
            String validation;
            if (details.isEmpty()) {
                validation = AMBIGUOUS_EVENT;
            } else if (hasDuplicate(details.get(), job.noticeId())) {
                validation = POSSIBLE_DUPLICATE;
            } else {
                // 동일한 일정이 추출 결과에 여러 번 포함되어도 한 번만 등록한다.
                newEvents.add(details.get());
                validation = ACCEPTED;
            }
            if (result.get(i) instanceof ObjectNode item) {
                item.put(VALIDATION_FIELD, validation);
            }
            if (!ACCEPTED.equals(validation) && reviewReason == null) {
                reviewReason = validation;
            }
        }

        // 검토 대상이 일부 남아 있어도 검증을 통과한 일정은 같은 트랜잭션에서 등록한다.
        // 작업 소유권이 만료되었거나 변경된 경우에는 일정도 등록하지 않는다.
        Status status = reviewReason == null ? Status.COMPLETED : Status.REVIEW_REQUIRED;
        if (jobs.finish(job, status, json.writeValueAsString(result), reviewReason, 0) && !newEvents.isEmpty()) {
            var now = clock.instant();
            events.saveAll(newEvents.stream()
                    .map(details -> new CalendarEvent(SourceType.AI, notice, details, now)).toList());
        }
    }

    // 추출 원본을 보존하면서 서버의 검증 메타데이터는 공지 변경 비교에서 제외한다.
    private JsonNode extractedSchedules(JsonNode stored) {
        var schedules = json.createArrayNode();
        for (JsonNode item : stored) {
            if (item instanceof ObjectNode candidate) {
                var copy = candidate.deepCopy();
                copy.remove(VALIDATION_FIELD);
                schedules.add(copy);
            } else {
                schedules.add(item);
            }
        }
        return schedules;
    }

    // 기존 API 응답 형식은 유지하고 관리자에게 검토가 필요한 후보만 노출한다.
    private JsonNode reviewSchedules(JsonNode stored) {
        var schedules = json.createArrayNode();
        for (JsonNode item : stored) {
            String validation = item.path(VALIDATION_FIELD).asText("");
            if (ACCEPTED.equals(validation)) {
                continue;
            }
            if (item instanceof ObjectNode candidate) {
                var copy = candidate.deepCopy();
                copy.remove(VALIDATION_FIELD);
                if (copy.path("reviewReason").asText("").isBlank()) {
                    if (AMBIGUOUS_EVENT.equals(validation)) {
                        copy.put("reviewReason", "공지 근거 또는 일정 정보를 확인해주세요.");
                    } else if (POSSIBLE_DUPLICATE.equals(validation)) {
                        copy.put("reviewReason", "기존 일정과 중복되는지 확인해주세요.");
                    }
                }
                schedules.add(copy);
            } else {
                schedules.add(item);
            }
        }
        return schedules;
    }

    private boolean hasDuplicate(Details details, long noticeId) {
        return events.findDuplicateCandidates(details.category(), details.startAt(), noticeId).stream()
                .map(CalendarEvent::getDetails)
                .anyMatch(existing -> existing.title().equalsIgnoreCase(details.title())
                        && Objects.equals(existing.endAt(), details.endAt()));
    }

    @Transactional(readOnly = true)
    public List<ReviewItem> findReviews(long afterId) {
        if (afterId < 0) {
            throw new BusinessException(ErrorCode.INVALID_INPUT, "afterId는 0 이상이어야 합니다.");
        }
        return jobs.findReviews(afterId).stream().map(row -> new ReviewItem(
                row.id(), row.noticeId(), row.bodyVersion(), row.title(), row.url(),
                reviewSchedules(json.readTree(row.result())), row.reason())).toList();
    }

    @Transactional
    public void resolveReview(long jobId) {
        if (!jobs.resolveReview(jobId)) {
            throw new BusinessException(ErrorCode.CALENDAR_EXTRACTION_NOT_FOUND);
        }
    }

    public record ReviewItem(long id, long noticeId, int bodyVersion, String noticeTitle, String noticeUrl,
                             JsonNode schedules, String reason) {}
}
