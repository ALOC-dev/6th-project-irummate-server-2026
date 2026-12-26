package com.irummate.domain.matching.controller;

import com.irummate.domain.matching.dto.MatchingConfigDto;
import com.irummate.domain.matching.service.MatchingConfigService;
import com.irummate.domain.user.repository.UsersRepository;
import com.irummate.global.config.SecurityConfig;
import com.irummate.global.jwt.JwtAuthenticationFilter;
import com.irummate.global.jwt.JwtProperties;
import com.irummate.global.jwt.JwtTokenProvider;
import com.irummate.global.security.SecurityErrorResponseWriter;
import com.irummate.global.util.HashIdsUtils;
import com.irummate.global.security.AccessTokenAuthenticationService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.time.LocalDateTime;

import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(controllers = MatchingConfigController.class, properties = {
        "spring.config.import=",
        "jwt.secret=matching-config-test-signing-key-at-least-32-bytes",
        "jwt.access-token-expiration=3600000",
        "hashids.salt=matching-config-test-salt",
        "hashids.minlength=8"
})
@EnableConfigurationProperties(JwtProperties.class)
@Import({SecurityConfig.class, SecurityErrorResponseWriter.class, JwtAuthenticationFilter.class,
        JwtTokenProvider.class, HashIdsUtils.class})
class MatchingConfigControllerTest {

    private static final String READ_PATH = "/api/matching/config";
    private static final String WRITE_PATH = "/api/admin/match/config";
    private static final LocalDateTime SURVEY_START = LocalDateTime.of(2026, 12, 1, 10, 30);
    private static final LocalDateTime MATCH_START = LocalDateTime.of(2026, 12, 5, 14, 15);
    private static final LocalDateTime MATCH_END = LocalDateTime.of(2026, 12, 10, 18, 45);

    @Autowired private MockMvc mvc;
    @MockitoBean private UsersRepository usersRepository;
    @MockitoBean private AccessTokenAuthenticationService accessTokens;
    @MockitoBean private MatchingConfigService matchingConfigService;

    @ParameterizedTest
    @ValueSource(strings = {"USER", "ADMIN"})
    void readsDatesForUsersAndAdmins(String role) throws Exception {
        when(matchingConfigService.getMatchDate())
                .thenReturn(new MatchingConfigDto(SURVEY_START, MATCH_START, MATCH_END));

        mvc.perform(get(READ_PATH).with(user("member").roles(role)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.surveyStartDate").value(SURVEY_START.toString()))
                .andExpect(jsonPath("$.data.matchStartDate").value(MATCH_START.toString()))
                .andExpect(jsonPath("$.data.matchEndDate").value(MATCH_END.toString()));
    }

    @ParameterizedTest
    @ValueSource(strings = {"2026-12-01", "2026-12-01T10:30:12", "2026-02-30T10:30", "2026-12-01T10:30Z"})
    void rejectsDatesWithoutValidLocalMinutePrecision(String start) throws Exception {
        mvc.perform(patch(WRITE_PATH).with(user("admin").roles("ADMIN"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"surveyStartDate":"%s","matchStartDate":"2026-12-05T14:15","matchEndDate":"2026-12-10T18:45"}
                                """.formatted(start)))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(matchingConfigService);
    }

    @Test
    void requiresMembershipForReadsAndAdminRoleForUpdates() throws Exception {
        mvc.perform(get(READ_PATH)).andExpect(status().isUnauthorized());
        mvc.perform(get(READ_PATH).with(user("guest").roles("GUEST")))
                .andExpect(status().isForbidden());
        mvc.perform(patch(WRITE_PATH).with(user("member").roles("USER")))
                .andExpect(status().isForbidden());
        verifyNoInteractions(matchingConfigService);

        mvc.perform(patch(WRITE_PATH).with(user("admin").roles("ADMIN"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"surveyStartDate":"2026-12-01T10:30","matchStartDate":"2026-12-05T14:15","matchEndDate":"2026-12-10T18:45"}
                                """))
                .andExpect(status().isOk());
        verify(matchingConfigService).setMatchDate(SURVEY_START, MATCH_START, MATCH_END);
    }
}
