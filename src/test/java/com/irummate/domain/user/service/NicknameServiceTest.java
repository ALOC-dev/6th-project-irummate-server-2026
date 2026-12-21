package com.irummate.domain.user.service;

import com.irummate.domain.user.repository.UsersRepository;
import com.irummate.global.exception.BusinessException;
import com.irummate.global.exception.ErrorCode;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class NicknameServiceTest {
    private final UsersRepository users = mock(UsersRepository.class);
    private final NicknameService service = new NicknameService(users);

    @Test void mapsOnlyNicknameConstraintToConflict() {
        var handler = new com.irummate.global.exception.GlobalExceptionController();
        var sql = new java.sql.SQLException("duplicate", "23505");
        var violation = new org.hibernate.exception.ConstraintViolationException(
                "duplicate", sql, "uk_users_nickname_live");
        var response = handler.handleIntegrityViolation(
                new org.springframework.dao.DataIntegrityViolationException("duplicate", violation));
        assertThat(response.getStatusCode().value()).isEqualTo(409);
        assertThat(response.getBody().getCode()).isEqualTo("DUPLICATE_NICKNAME");
        var unrelated = handler.handleIntegrityViolation(
                new org.springframework.dao.DataIntegrityViolationException("other"));
        assertThat(unrelated.getStatusCode().value()).isEqualTo(500);
    }

    @Test void rejectsDuplicateAndExcludesCurrentUser() {
        when(users.isNicknameTaken("Alice", 7L)).thenReturn(true);
        assertThatThrownBy(() -> service.validateForUpdate("Alice", 7L))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.DUPLICATE_NICKNAME));
    }

    @Test void keepsOwnNicknameAndTrimsSpaces() {
        assertThat(service.validateForUpdate("Alice", 7L)).isEqualTo("Alice");
        verify(users).isNicknameTaken("Alice", 7L);
    }

    @Test void rejectsBlankAndOverlongNames() {
        assertThatThrownBy(() -> service.validateForUpdate("   ", 7L)).isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> service.validateForUpdate("a".repeat(256), 7L)).isInstanceOf(BusinessException.class);
        verifyNoInteractions(users);
    }

    @Test void rejectsInvalidCharactersAndLengths() {
        for (String name : new String[]{"a", "abcdefghijk", "a b", "a!", " Alice "}) {
            assertThatThrownBy(() -> service.validateForUpdate(name, 7L))
                    .isInstanceOf(BusinessException.class);
        }
        verifyNoInteractions(users);
    }

    @Test void nicknameIsSetOnceAndImageCanStillChange() {
        var user = com.irummate.domain.user.entity.Users.builder().build();
        assertThat(user.getNickname()).isNull();
        user.updateProfile("Alice", null);
        user.updateProfile(null, "profile-avatar-1.png");
        assertThat(user.getProfileImageUrl()).isEqualTo("profile-avatar-1.png");
        assertThatThrownBy(() -> user.updateProfile("Alice", null))
                .isInstanceOfSatisfying(BusinessException.class,
                    e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.NICKNAME_ALREADY_SET));
        var withdrawn = com.irummate.domain.user.entity.Users.builder().oauthId("123").nickname("Alice").build();
        withdrawn.withdraw();
        assertThat(withdrawn.getNickname()).isNull();
    }
}
