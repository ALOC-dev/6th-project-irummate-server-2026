package com.irummate.domain.recruitment.controller;

import com.irummate.domain.recruitment.dto.RecruitmentCreateResponseDto;
import com.irummate.domain.recruitment.dto.RecruitmentDetailResponseDto;
import com.irummate.domain.recruitment.dto.RecruitmentSort;
import com.irummate.domain.recruitment.entity.Recruitments;
import com.irummate.domain.recruitment.dto.RecruitmentListResponseDto;
import com.irummate.domain.recruitment.dto.RecruitmentCursorDto;
import com.irummate.domain.recruitment.dto.RecruitmentResponseDto;
import com.irummate.domain.recruitment.entity.RecruitmentCategory;
import com.irummate.domain.recruitment.service.RecruitmentService;
import com.irummate.global.exception.GlobalExceptionController;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.method.annotation.AuthenticationPrincipalArgumentResolver;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.LocalDateTime;
import java.util.List;

import static com.irummate.domain.recruitment.RecruitmentTestIds.postUuid;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class RecruitmentCursorControllerTest {
    private final RecruitmentService service = mock(RecruitmentService.class);
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(1L, null, List.of()));
        mvc = MockMvcBuilders.standaloneSetup(new RecruitmentController(service))
                .setCustomArgumentResolvers(new AuthenticationPrincipalArgumentResolver())
                .setControllerAdvice(new GlobalExceptionController())
                .build();
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @ParameterizedTest
    @CsvSource({
            "cursorCreatedAt,not-a-date",
            "cursorId,not-a-number",
            "cursorId,103",
            "size,not-a-number",
            "size,2147483648",
            "category,NOT_A_CATEGORY",
            "sort,NOT_A_SORT",
            "cursorDeadlineAt,not-a-date"
    })
    void malformedListQueryReturnsBadRequestBeforeService(String parameter, String value) throws Exception {
        mvc.perform(get("/api/recruitments").param(parameter, value))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400));
        verifyNoInteractions(service);
    }

    @Test
    void firstRequestReturnsCursorEnvelopeAndEmptyItems() throws Exception {
        when(service.getRecruitments(1L, null, RecruitmentSort.LATEST, null, null, null, 10)).thenReturn(emptyResponse());

        mvc.perform(get("/api/recruitments"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items").isArray())
                .andExpect(jsonPath("$.data.items").isEmpty())
                .andExpect(jsonPath("$.data.hasNext").value(false));
        verify(service).getRecruitments(1L, null, RecruitmentSort.LATEST, null, null, null, 10);
    }

    @Test
    void cursorTimestampBindsWithoutLosingFractionalSeconds() throws Exception {
        LocalDateTime time = LocalDateTime.parse("2026-11-15T12:00:00.123456");
        when(service.getRecruitments(1L, RecruitmentCategory.MEAL, RecruitmentSort.LATEST, time, null, postUuid(103), 20)).thenReturn(emptyResponse());

        mvc.perform(get("/api/recruitments")
                        .param("category", "MEAL")
                        .param("cursorCreatedAt", "2026-11-15T12:00:00.123456")
                        .param("cursorId", postUuid(103).toString())
                        .param("size", "20"))
                .andExpect(status().isOk());
        verify(service).getRecruitments(1L, RecruitmentCategory.MEAL, RecruitmentSort.LATEST, time, null, postUuid(103), 20);
    }

    @Test
    void creationReturnsPublicIdInBodyAndDetailLocation() throws Exception {
        var post = Recruitments.builder().id(11L).build();
        var id = post.getPublicId();
        when(service.createRecruitment(eq(1L), any())).thenReturn(RecruitmentCreateResponseDto.from(post));
        when(service.getRecruitment(1L, id)).thenReturn(RecruitmentDetailResponseDto.builder().recruitmentId(id).build());

        var result = mvc.perform(post("/api/recruitments").contentType("application/json").content("""
                        {"category":"MEAL","title":"저녁 식사","activityAt":"2099-01-01T18:00:00","maxParticipants":2}
                        """))
                .andExpect(status().isCreated())
                .andExpect(header().string("Location", "/api/recruitments/" + id))
                .andExpect(jsonPath("$.data.recruitmentId").value(id.toString()))
                .andExpect(jsonPath("$.data.id").doesNotExist())
                .andReturn();

        mvc.perform(get(result.getResponse().getHeader("Location")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.recruitmentId").value(id.toString()));
        mvc.perform(get("/api/recruitments/11")).andExpect(status().isBadRequest());
    }

    private RecruitmentListResponseDto emptyResponse() {
        return RecruitmentListResponseDto.builder().items(List.of()).hasNext(false).nextCursor(null).build();
    }

    @Test
    void closingSoonBindsDeadlineCursorAndReturnsOnlyDeadlinePosition() throws Exception {
        LocalDateTime time = LocalDateTime.parse("2026-11-16T12:00:00.123456");
        var response = RecruitmentListResponseDto.builder()
                .items(List.of(RecruitmentResponseDto.builder().recruitmentId(postUuid(80)).bookmarked(true).build()))
                .hasNext(true).nextCursor(new RecruitmentCursorDto(null, time.plusHours(1), postUuid(80))).build();
        when(service.getRecruitments(1L, RecruitmentCategory.MEAL, RecruitmentSort.CLOSING_SOON,
                null, time, postUuid(103), 20)).thenReturn(response);

        mvc.perform(get("/api/recruitments").param("category", "MEAL").param("sort", "CLOSING_SOON")
                        .param("cursorDeadlineAt", time.toString()).param("cursorId", postUuid(103).toString()).param("size", "20"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].recruitmentId").value(postUuid(80).toString()))
                .andExpect(jsonPath("$.data.items[0].bookmarked").value(true))
                .andExpect(jsonPath("$.data.nextCursor.deadlineAt").value(time.plusHours(1).toString()))
                .andExpect(jsonPath("$.data.nextCursor.createdAt").doesNotExist())
                .andExpect(jsonPath("$.data.nextCursor.id").value(postUuid(80).toString()));
        verify(service).getRecruitments(1L, RecruitmentCategory.MEAL, RecruitmentSort.CLOSING_SOON, null, time, postUuid(103), 20);
    }

    @Test
    void latestResponseKeepsExistingCursorShape() throws Exception {
        LocalDateTime time = LocalDateTime.parse("2026-11-16T12:00:00.123456");
        when(service.getRecruitments(1L, null, RecruitmentSort.LATEST, null, null, null, 10))
                .thenReturn(RecruitmentListResponseDto.builder()
                        .items(List.of(RecruitmentResponseDto.builder().recruitmentId(postUuid(80)).build()))
                        .hasNext(true).nextCursor(new RecruitmentCursorDto(time, null, postUuid(80))).build());

        mvc.perform(get("/api/recruitments").param("sort", "LATEST"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.nextCursor.createdAt").value(time.toString()))
                .andExpect(jsonPath("$.data.nextCursor.deadlineAt").doesNotExist());
    }
}
