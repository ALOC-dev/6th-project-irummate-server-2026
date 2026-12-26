package com.irummate.domain.notice.service;

import com.irummate.domain.calendar.repository.CalendarExtractionJobRepository;
import com.irummate.domain.notice.dto.NoticeIngestRequestDto;
import com.irummate.domain.notice.repository.NoticeRepository;
import com.irummate.domain.notification.service.NotificationService;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;

import static org.mockito.Mockito.*;

class NoticeServiceNotificationTest {
    private final NoticeRepository notices = mock(NoticeRepository.class);
    private final CalendarExtractionJobRepository extraction = mock(CalendarExtractionJobRepository.class);
    private final NotificationService notifications = mock(NotificationService.class);
    private final NoticeService service = new NoticeService(notices, extraction,
            mock(ApplicationEventPublisher.class), notifications);
    private final LocalDate today = LocalDate.now(ZoneId.of("Asia/Seoul"));

    @Test
    void onlyNewRecentNoticesNotifyAndAllChangesStillExtract() {
        var recent = item("1", today);
        var changed = item("2", today);
        var unchanged = item("3", today);
        var old = item("4", today.minusDays(2));
        var yesterday = item("5", today.minusDays(1));
        revision(recent, 1L, true);
        revision(changed, 2L, false);
        revision(old, 4L, true);
        revision(yesterday, 5L, true);
        when(notices.upsert("3", unchanged.getTitle(), today, unchanged.getUrl())).thenReturn(Optional.empty());

        service.ingest(new NoticeIngestRequestDto(List.of(recent, recent, changed, unchanged, old, yesterday)));

        verify(notifications).publishDormNotice("1", recent.getTitle());
        verify(notifications).publishDormNotice("5", yesterday.getTitle());
        verifyNoMoreInteractions(notifications);
        for (long id : List.of(1L, 2L, 4L, 5L)) {
            verify(extraction).enqueue(id, 1);
        }
        verifyNoMoreInteractions(extraction);
    }

    private NoticeIngestRequestDto.Item item(String id, LocalDate date) {
        return new NoticeIngestRequestDto.Item(id, "title " + id, date,
                "https://dormitory.uos.ac.kr/dormitory/web/bbs/dormitory_notice/" + id, null);
    }

    private void revision(NoticeIngestRequestDto.Item item, long id, boolean inserted) {
        var result = mock(NoticeRepository.NoticeRevision.class);
        when(result.getId()).thenReturn(id);
        when(result.getInserted()).thenReturn(inserted);
        when(result.getBodyVersion()).thenReturn(1);
        when(notices.upsert(item.getExternalId(), item.getTitle(), item.getPublishedAt(), item.getUrl()))
                .thenReturn(Optional.of(result));
    }
}
