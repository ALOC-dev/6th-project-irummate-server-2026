package com.irummate.domain.recruitment.service;

import com.irummate.domain.chat.service.RecruitmentChatRoomService;

import com.irummate.domain.recruitment.dto.RecruitmentCreateRequestDto;
import com.irummate.domain.recruitment.dto.RecruitmentUpdateRequestDto;
import com.irummate.domain.recruitment.entity.*;
import com.irummate.domain.recruitment.repository.RecruitmentBookmarksRepository;
import com.irummate.domain.recruitment.repository.RecruitmentParticipantsRepository;
import com.irummate.domain.recruitment.repository.RecruitmentsRepository;
import com.irummate.domain.user.entity.Users;
import com.irummate.domain.user.repository.UsersRepository;
import com.irummate.global.util.HashIdsUtils;
import com.irummate.global.exception.BusinessException;
import com.irummate.global.exception.ErrorCode;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Query;
import jakarta.validation.Validation;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.json.JsonMapper;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Optional;

import static com.irummate.domain.recruitment.RecruitmentTestIds.postUuid;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class RecruitmentScheduleServiceTest {
    private final RecruitmentsRepository recruitments = mock(RecruitmentsRepository.class);
    private final RecruitmentParticipantsRepository participants = mock(RecruitmentParticipantsRepository.class);
    private final UsersRepository users = mock(UsersRepository.class);
    private final RecruitmentNotificationService recruitmentNotifications = mock(RecruitmentNotificationService.class);
    private final RecruitmentService service = new RecruitmentService(recruitments, participants, users,
            mock(RecruitmentBookmarksRepository.class), Clock.system(ZoneId.of("Asia/Seoul")),
            mock(RecruitmentChatRoomService.class), recruitmentNotifications, new HashIdsUtils("test-salt", "8"));
    private final LocalDateTime now = LocalDateTime.now(ZoneId.of("Asia/Seoul")).withNano(0);
    private final JsonMapper mapper = JsonMapper.builder().build();

    @ParameterizedTest
    @EnumSource(RecruitmentCategory.class)
    void creationUsesSameAutomaticScheduleForEveryCategory(RecruitmentCategory category) {
        when(users.findByIdForUpdate(1L)).thenReturn(Optional.of(author()));
        when(recruitments.save(any())).thenAnswer(invocation -> {
            Recruitments recruitment = invocation.getArgument(0);
            ReflectionTestUtils.setField(recruitment, "id", 11L);
            return recruitment;
        });
        RecruitmentCreateRequestDto request = RecruitmentCreateRequestDto.builder()
                .category(category).title("모집글").activityAt(now.plusHours(2)).maxParticipants(2)
                .priceType(category == RecruitmentCategory.GROUP_BUY ? RecruitmentPriceType.FIXED : null)
                .amount(category == RecruitmentCategory.GROUP_BUY ? 1000 : null).build();

        service.createRecruitment(1L, request);

        ArgumentCaptor<Recruitments> saved = ArgumentCaptor.forClass(Recruitments.class);
        verify(recruitments).save(saved.capture());
        assertEquals(now.plusMinutes(90), saved.getValue().getDeadlineAt());
        assertEquals(now.plusHours(2), saved.getValue().getActivityAt());
        assertEquals(1, saved.getValue().getNowParticipants());
        assertEquals(3, saved.getValue().getMaxParticipants());
        ArgumentCaptor<RecruitmentParticipants> host = ArgumentCaptor.forClass(RecruitmentParticipants.class);
        verify(participants).save(host.capture());
        assertSame(saved.getValue(), host.getValue().getRecruitment());
        assertEquals(RecruitmentParticipantRole.HOST, host.getValue().getRole());
    }

    @Test
    void creationWithinOneHourDoesNotSavePostOrHost() {
        when(users.findByIdForUpdate(1L)).thenReturn(Optional.of(author()));
        var request = RecruitmentCreateRequestDto.builder().category(RecruitmentCategory.MEAL)
                .title("급구").activityAt(now.plusMinutes(59)).maxParticipants(2).build();

        assertEquals(ErrorCode.INVALID_RECRUITMENT_PERIOD, assertThrows(BusinessException.class,
                () -> service.createRecruitment(1L, request)).getErrorCode());
        verify(recruitments, never()).save(any());
        verifyNoInteractions(participants);
    }

    @Test
    void capacityIncludesHostAndCannotExceedFiftyOnCreateOrUpdate() {
        when(users.findByIdForUpdate(1L)).thenReturn(Optional.of(author()));
        when(recruitments.save(any())).thenAnswer(invocation -> {
            Recruitments recruitment = invocation.getArgument(0);
            ReflectionTestUtils.setField(recruitment, "id", 11L);
            return recruitment;
        });
        var valid = RecruitmentCreateRequestDto.builder().category(RecruitmentCategory.MEAL)
                .title("모집글").activityAt(now.plusHours(2)).maxParticipants(49).build();
        var invalid = RecruitmentCreateRequestDto.builder().category(RecruitmentCategory.MEAL)
                .title("모집글").activityAt(now.plusHours(2)).maxParticipants(50).build();
        try (var factory = Validation.buildDefaultValidatorFactory()) {
            var validator = factory.getValidator();
            assertTrue(validator.validate(valid).isEmpty());
            assertFalse(validator.validate(invalid).isEmpty());
            assertTrue(validator.validate(RecruitmentUpdateRequestDto.builder().maxParticipants(49).build()).isEmpty());
            assertFalse(validator.validate(RecruitmentUpdateRequestDto.builder().maxParticipants(50).build()).isEmpty());
        }
        assertEquals(ErrorCode.INVALID_INPUT, assertThrows(BusinessException.class,
                () -> service.createRecruitment(1L, invalid)).getErrorCode());
        service.createRecruitment(1L, valid);
        ArgumentCaptor<Recruitments> saved = ArgumentCaptor.forClass(Recruitments.class);
        verify(recruitments).save(saved.capture());
        Recruitments post = saved.getValue();
        assertEquals(50, post.getMaxParticipants());

        EntityManager em = mock(EntityManager.class);
        when(em.createNativeQuery("SET LOCAL lock_timeout = '1500ms'")).thenReturn(mock(Query.class));
        ReflectionTestUtils.setField(service, "entityManager", em);
        when(recruitments.findByPublicIdForUpdate(post.getPublicId())).thenReturn(Optional.of(post));
        assertEquals(ErrorCode.INVALID_INPUT, assertThrows(BusinessException.class,
                () -> service.updateRecruitment(1L, post.getPublicId(), RecruitmentUpdateRequestDto.builder().maxParticipants(50).build())).getErrorCode());
        assertEquals(ErrorCode.INVALID_INPUT, assertThrows(BusinessException.class,
                () -> post.update(null, null, null, 51, null, null, now)).getErrorCode());
        assertEquals(50, service.updateRecruitment(1L, post.getPublicId(), RecruitmentUpdateRequestDto.builder().maxParticipants(49).build()).getMaxParticipants());
    }

    @Test
    void bannedAuthorCannotCreateAfterAccountLock() {
        Users banned = author();
        banned.ban();
        when(users.findByIdForUpdate(1L)).thenReturn(Optional.of(banned));
        var request = RecruitmentCreateRequestDto.builder().category(RecruitmentCategory.MEAL)
                .title("모집글").activityAt(now.plusHours(2)).maxParticipants(2).build();
        assertEquals(ErrorCode.ACCOUNT_BANNED, assertThrows(BusinessException.class,
                () -> service.createRecruitment(1L, request)).getErrorCode());
        verifyNoInteractions(recruitments, participants);
    }

    @Test
    void requestNeedsOnlyActivityAndCannotOverrideDeadline() {
        String fields = "\"category\":\"MEAL\",\"title\":\"모집글\",\"activityAt\":\"" + now.plusDays(2)
                + "\",\"maxParticipants\":2";
        var request = mapper.readValue("{" + fields + "}", RecruitmentCreateRequestDto.class);
        var withIgnoredDeadline = mapper.readValue("{" + fields + ",\"deadlineAt\":\"2000-01-01T00:00:00\"}",
                RecruitmentCreateRequestDto.class);
        var deadlineOnlyUpdate = mapper.readValue("{\"deadlineAt\":\"2035-01-01T00:00:00\"}",
                RecruitmentUpdateRequestDto.class);

        try (var factory = Validation.buildDefaultValidatorFactory()) {
            assertTrue(factory.getValidator().validate(request).isEmpty());
            assertTrue(factory.getValidator().validate(withIgnoredDeadline).isEmpty());
            assertFalse(factory.getValidator().validate(deadlineOnlyUpdate).isEmpty());
        }
        assertFalse(mapper.writeValueAsString(request).contains("deadlineAt"));
        assertFalse(deadlineOnlyUpdate.isUpdateRequested());
    }

    @Test
    void updateServiceRecalculatesDeadlineFromNewActivity() {
        EntityManager em = mock(EntityManager.class);
        when(em.createNativeQuery("SET LOCAL lock_timeout = '1500ms'")).thenReturn(mock(Query.class));
        ReflectionTestUtils.setField(service, "entityManager", em);
        Recruitments recruitment = Recruitments.builder().id(11L).publicId(postUuid(11)).author(author()).title("모집글")
                .category(RecruitmentCategory.MEAL).status(RecruitmentStatus.OPEN).visibility(RecruitmentVisibility.VISIBLE)
                .activityAt(now.plusDays(1)).deadlineAt(now.plusDays(1).minusMinutes(30))
                .activityReminded(true).nowParticipants(1).maxParticipants(3).build();
        when(recruitments.findByPublicIdForUpdate(postUuid(11))).thenReturn(Optional.of(recruitment));

        var response = service.updateRecruitment(1L, postUuid(11),
                RecruitmentUpdateRequestDto.builder().activityAt(now.plusHours(2)).build());

        assertEquals(now.plusHours(2), response.getActivityAt());
        assertEquals(now.plusMinutes(90), response.getDeadlineAt());
        assertFalse(recruitment.isActivityReminded());
        verify(recruitments).flush();
        verify(recruitmentNotifications).activityDetailsChanged(recruitment);

        service.updateRecruitment(1L, postUuid(11),
                RecruitmentUpdateRequestDto.builder().title("새 제목").build());
        verifyNoMoreInteractions(recruitmentNotifications);
    }

    private Users author() {
        Users author = Users.builder().nickname("작성자").build();
        ReflectionTestUtils.setField(author, "id", 1L);
        return author;
    }
}
