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
        assertThat(response.getBody().getCode()).isEqualTo("NICKNAME_ALREADY_EXISTS");
        var unrelated = handler.handleIntegrityViolation(
                new org.springframework.dao.DataIntegrityViolationException("other"));
        assertThat(unrelated.getStatusCode().value()).isEqualTo(500);
    }

    @Test void rejectsDuplicateAndExcludesCurrentUser() {
        when(users.isNicknameTaken("Alice", 7L)).thenReturn(true);
        assertThatThrownBy(() -> service.validateForUpdate("  Alice  ", 7L))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.NICKNAME_ALREADY_EXISTS));
    }

    @Test void keepsOwnNicknameAndTrimsSpaces() {
        assertThat(service.validateForUpdate("  Alice  ", 7L)).isEqualTo("Alice");
        verify(users).isNicknameTaken("Alice", 7L);
    }

    @Test void rejectsBlankAndOverlongNames() {
        assertThatThrownBy(() -> service.validateForUpdate("   ", 7L)).isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> service.validateForUpdate("a".repeat(256), 7L)).isInstanceOf(BusinessException.class);
        verifyNoInteractions(users);
    }

    @Test void assignsSuffixOnSocialCollision() {
        when(users.isNicknameTaken("Alice", -1L)).thenReturn(true);
        assertThat(service.generateForRegistration(" Alice ")).startsWith("Alice_").hasSize(42);
    }

    @Test void usesFallbackAndLimitsGeneratedLength() {
        assertThat(service.generateForRegistration(null)).isEqualTo("이룸이");
        when(users.isNicknameTaken("a".repeat(218), -1L)).thenReturn(true);
        assertThat(service.generateForRegistration("a".repeat(300))).hasSize(255);
    }
}
