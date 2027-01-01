package com.irummate.domain.user.service;

import com.irummate.domain.user.dto.*;
import com.irummate.domain.survey.dto.UserPreferencesRequestDto;
import com.irummate.domain.user.entity.*;
import com.irummate.domain.user.repository.*;
import com.irummate.domain.survey.service.SurveyService;
import com.irummate.domain.survey.repository.UserPreferencesRepository;
import com.irummate.domain.matching.service.MatchingPeriodProvider;
import com.irummate.global.exception.*;
import com.irummate.domain.auth.repository.LoginSessionRepository;
import com.irummate.domain.auth.service.*;
import com.irummate.global.config.KakaoProperties;
import com.irummate.global.s3.S3Utils;
import com.irummate.domain.user.init.UserSchemaInitializer;
import jakarta.validation.Validation;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import java.lang.reflect.Field;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

class UserAuditFixesTest {
    @Test void requestDtoRejectsOversizedFields() throws Exception {
        var v = Validation.buildDefaultValidatorFactory().getValidator();
        for (String field : new String[]{"realName", "studentId", "department"}) {
            UserDetailsRequestDto d = new UserDetailsRequestDto(); Field f = UserDetailsRequestDto.class.getDeclaredField(field); f.setAccessible(true); f.set(d, "x".repeat(field.equals("realName") ? 51 : field.equals("studentId") ? 21 : 101));
            assertThat(v.validate(d)).isNotEmpty();
        }
    }
    @Test void updateDtoRejectsOversizedFields() throws Exception {
        var v = Validation.buildDefaultValidatorFactory().getValidator(); UserDetailsUpdateRequestDto d = new UserDetailsUpdateRequestDto();
        Field f = UserDetailsUpdateRequestDto.class.getDeclaredField("realName"); f.setAccessible(true); f.set(d, "x".repeat(51)); assertThat(v.validate(d)).isNotEmpty();
    }
    @Test void initializerCreatesPartialIndex() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class); new UserSchemaInitializer(jdbc).run(null);
        verify(jdbc).execute(argThat((String sql) -> sql.contains("uk_users_nickname_live") && sql.contains("WHERE status <> 'WITHDRAWN'")));
    }

    @Test
    void initializerCanBeDisabledWhenSchemaIsManagedSeparately() {
        JdbcTemplate jdbcTemplate = mock(JdbcTemplate.class);
        var contextRunner = new ApplicationContextRunner()
                .withUserConfiguration(UserSchemaInitializer.class)
                .withBean(JdbcTemplate.class, () -> jdbcTemplate);

        contextRunner.run(context -> assertThat(context).hasSingleBean(UserSchemaInitializer.class));
        contextRunner.withPropertyValues("app.schema.initialize-nickname-index=false")
                .run(context -> assertThat(context).doesNotHaveBean(UserSchemaInitializer.class));
    }

    @Test void withdrawnUserCannotWriteDetailsOrSurvey() {
        UsersRepository users = mock(UsersRepository.class); UserPreferencesRepository prefs = mock(UserPreferencesRepository.class);
        Users withdrawn = Users.builder().provider(AuthProvider.KAKAO).oauthId("k1").nickname("n1").build(); withdrawn.withdraw();
        when(users.findByIdForUpdate(1L)).thenReturn(java.util.Optional.of(withdrawn));
        UserDetailsService details = new UserDetailsService(users, mock(NicknameService.class), mock(AppleCredentialService.class), mock(com.irummate.domain.privacy.service.PrivacyConsentService.class), mock(UserDetailsRepository.class), mock(LoginSessionRepository.class), mock(com.irummate.domain.certification.repository.CertificationRepository.class), prefs, mock(com.irummate.domain.matching.repository.MatchRepository.class), mock(com.irummate.domain.chat.repository.ChatRoomRepository.class), mock(com.irummate.domain.chat.repository.ChatMessageRepository.class), mock(com.irummate.domain.recruitment.service.RecruitmentAccountCleanupService.class), mock(S3Utils.class), mock(KakaoProperties.class), mock(org.springframework.web.client.RestTemplate.class), mock(PhoneVerificationService.class));
        SurveyService survey = new SurveyService(users, prefs, mock(MatchingPeriodProvider.class), java.time.Clock.systemUTC());
        assertThatThrownBy(() -> details.updateProfile(1L, new UserProfileUpdateRequestDto())).isInstanceOfSatisfying(BusinessException.class, e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.ACCOUNT_WITHDRAWN));
        UserPreferencesRequestDto request = mock(UserPreferencesRequestDto.class);
        assertThatThrownBy(() -> survey.saveSurveyStatus(1L, request)).isInstanceOfSatisfying(BusinessException.class, e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.ACCOUNT_WITHDRAWN));
        assertThatThrownBy(() -> survey.updateSurveyStatus(1L, request)).isInstanceOfSatisfying(BusinessException.class, e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.ACCOUNT_WITHDRAWN));
        verifyNoInteractions(prefs);
    }
}


