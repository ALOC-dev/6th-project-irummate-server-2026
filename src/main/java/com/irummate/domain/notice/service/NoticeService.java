package com.irummate.domain.notice.service;

import com.irummate.domain.calendar.repository.CalendarExtractionJobRepository;
import com.irummate.domain.notice.dto.NoticeResponseDto;
import com.irummate.domain.notice.dto.NoticeIngestRequestDto;
import com.irummate.domain.notice.dto.NoticeIngestResponseDto;
import java.util.TreeMap;
import com.irummate.domain.notice.dto.NoticesResponseDto;
import com.irummate.domain.notice.event.NoticesIngested;
import com.irummate.domain.notice.repository.NoticeRepository;
import com.irummate.domain.notification.service.NotificationService;
import com.irummate.global.exception.BusinessException;
import com.irummate.global.exception.ErrorCode;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.ZoneId;


@Service
public class NoticeService {
    private final NoticeRepository noticeRepository;
    private final CalendarExtractionJobRepository extractionJobs;
    private final ApplicationEventPublisher events;
    private final NotificationService notifications;

    public NoticeService(NoticeRepository noticeRepository, CalendarExtractionJobRepository extractionJobs,
                         ApplicationEventPublisher events, NotificationService notifications) {
        this.noticeRepository = noticeRepository;
        this.extractionJobs = extractionJobs;
        this.events = events;
        this.notifications = notifications;
    }

    @Transactional
    public NoticeIngestResponseDto ingest(NoticeIngestRequestDto requestDto) {
        // 중복은 마지막 항목을 사용하고 ID 순서로 잠금을 획득한다.
        var unique = new TreeMap<String, NoticeIngestRequestDto.Item>();
        requestDto.getNotices().forEach(item -> unique.put(item.getExternalId(), item));
        int inserted = 0, updated = 0, unchanged = 0;
        // 초기 수집/재수집 시 오래된 공지까지 푸시하지 않는다 (한국 날짜 기준 오늘·어제).
        LocalDate today = LocalDate.now(ZoneId.of("Asia/Seoul"));
        for (var item : unique.values()) {
            var result = noticeRepository.upsert(item.getExternalId(), item.getTitle(),
                    item.getPublishedAt(), item.getUrl());
            result.ifPresent(revision -> extractionJobs.enqueue(revision.getId(), revision.getBodyVersion()));
            if (result.isEmpty()) {
                unchanged++;
            } else if (result.get().getInserted()) {
                inserted++;
                if (!item.getPublishedAt().isBefore(today.minusDays(1)) && !item.getPublishedAt().isAfter(today)) {
                    notifications.publishDormNotice(item.getExternalId(), item.getTitle());
                }
            } else {
                updated++;
            }
        }
        events.publishEvent(new NoticesIngested());
        return new NoticeIngestResponseDto(inserted, updated, unchanged);
    }

    @Transactional(readOnly = true)
    public NoticesResponseDto findNotices(int page, int size, String keyword) {
        if (page < 0 || size < 1 || size > 100 || (long) page * size > Integer.MAX_VALUE) {
            throw new BusinessException(ErrorCode.INVALID_INPUT, "page must be nonnegative and size must be between 1 and 100");
        }
        if (keyword != null && keyword.length() > 500) {
            throw new BusinessException(ErrorCode.INVALID_INPUT, "keyword must not exceed 500 characters");
        }
        var pageable = PageRequest.of(page, size, Sort.by(Sort.Direction.DESC, "publishedAt", "id"));
        var result = keyword == null || keyword.isBlank()
                ? noticeRepository.findAll(pageable)
                : noticeRepository.findByTitleContainingIgnoreCase(keyword.strip(), pageable);
        return NoticesResponseDto.from(result.map(NoticeResponseDto::from));
    }
}
