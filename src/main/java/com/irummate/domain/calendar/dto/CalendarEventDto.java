package com.irummate.domain.calendar.dto;

import com.irummate.domain.calendar.entity.CalendarEvent;
import com.irummate.domain.calendar.entity.CalendarEvent.Category;
import com.irummate.domain.calendar.entity.CalendarEvent.SourceType;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

import java.time.OffsetDateTime;

public final class CalendarEventDto {
    private CalendarEventDto() {}

    public record Request(
            @NotBlank @Size(max = 200) String title,
            @NotNull Category category,
            @Size(max = 200) String audience,
            @Size(max = 5000) String description,
            @NotNull Boolean allDay,
            @NotNull OffsetDateTime startAt,
            OffsetDateTime endAt,
            @Positive Long noticeId
    ) {}

    // Swagger 전용 부분 수정 스키마. 실제 요청은 필드 누락과 null을 구분하는 ObjectNode로 처리한다.
    @Schema(name = "CalendarEventPatch", description = "수정할 필드만 전달합니다. 생략한 필드는 유지되며, 선택 항목에 null을 전달하면 값이 초기화됩니다(일정 규칙에 따른 기본값이 적용될 수 있습니다).",
            minProperties = 1, additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
    public record Patch(
            @Schema(requiredMode = Schema.RequiredMode.NOT_REQUIRED, minLength = 1, maxLength = 200) String title,
            @Schema(requiredMode = Schema.RequiredMode.NOT_REQUIRED) Category category,
            @Schema(requiredMode = Schema.RequiredMode.NOT_REQUIRED, nullable = true, types = {"string", "null"}, maxLength = 200) String audience,
            @Schema(requiredMode = Schema.RequiredMode.NOT_REQUIRED, nullable = true, types = {"string", "null"}, maxLength = 5000) String description,
            @Schema(requiredMode = Schema.RequiredMode.NOT_REQUIRED) Boolean allDay,
            @Schema(requiredMode = Schema.RequiredMode.NOT_REQUIRED) OffsetDateTime startAt,
            @Schema(requiredMode = Schema.RequiredMode.NOT_REQUIRED, nullable = true, types = {"string", "null"}, format = "date-time") OffsetDateTime endAt,
            @Schema(requiredMode = Schema.RequiredMode.NOT_REQUIRED, nullable = true, types = {"integer", "null"}, format = "int64", minimum = "1",
                    description = "연결할 공지 ID. 자동 등록 일정의 원문 공지는 변경할 수 없습니다.") Long noticeId
    ) {}

    @Schema(name = "CalendarEvent")
    public record Item(long id, String title, Category category, String audience, String description, boolean allDay,
                       OffsetDateTime startAt, OffsetDateTime endAt, SourceType sourceType, Long noticeId,
                       String noticeUrl) {
        public static Item from(CalendarEvent event, Request data) {
            return new Item(event.getId(), data.title(), data.category(), data.audience(), data.description(),
                    data.allDay(), data.startAt(), data.endAt(), event.getSourceType(), data.noticeId(),
                    event.getNotice() == null ? null : event.getNotice().getUrl());
        }
    }
}
