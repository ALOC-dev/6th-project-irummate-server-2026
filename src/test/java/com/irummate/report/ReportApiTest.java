package com.irummate.report;

import com.irummate.domain.auth.entity.OnboardingStage;
import com.irummate.domain.certification.repository.CertificationRepository;
import com.irummate.domain.matching.repository.MatchingConfigRepository;
import com.irummate.domain.report.controller.ReportController;
import com.irummate.domain.report.entity.Report;
import com.irummate.domain.report.entity.ReportStatus;
import com.irummate.domain.report.repository.ReportRepository;
import com.irummate.domain.report.service.ReportService;
import com.irummate.domain.survey.repository.UserPreferencesRepository;
import com.irummate.domain.user.entity.UserRole;
import com.irummate.domain.user.entity.UserStatus;
import com.irummate.domain.user.entity.Users;
import com.irummate.domain.user.repository.UserDetailsRepository;
import com.irummate.domain.user.repository.UsersRepository;
import com.irummate.global.aop.ValidationAspect;
import com.irummate.global.config.SecurityConfig;
import com.irummate.global.security.SecurityErrorResponseWriter;
import com.irummate.global.jwt.JwtAuthenticationFilter;
import com.irummate.global.jwt.JwtProperties;
import com.irummate.global.jwt.JwtTokenProvider;
import com.irummate.global.util.HashIdsUtils;
import com.irummate.global.security.AccessTokenAuthenticationService;
import com.irummate.domain.matching.service.MatchingPeriodProvider;
import java.time.Instant;
import java.util.UUID;
import java.time.Clock;
import java.time.ZoneId;
import org.springframework.context.annotation.Bean;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.EnableAspectJAutoProxy;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.json.JsonMapper;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

// 기존 JWT 필터·인가 AOP·실제 ReportService를 거쳐 요청과 저장 데이터를 검증한다.
@WebMvcTest(controllers = ReportController.class, properties = {
        "jwt.secret=report-test-secret-key-with-at-least-32-bytes",
        "jwt.access-token-expiration=3600000", "jwt.refresh-token-expiration=1209600000",
        "hashids.salt=report-test-salt", "hashids.minlength=8"
})
@Import({SecurityConfig.class, SecurityErrorResponseWriter.class, JwtAuthenticationFilter.class, JwtTokenProvider.class, JwtProperties.class,
        HashIdsUtils.class, ValidationAspect.class, ReportService.class, ReportApiTest.AopConfig.class})
class ReportApiTest {
    @TestConfiguration(proxyBeanMethods = false)
    @EnableAspectJAutoProxy
    static class AopConfig {
        @Bean Clock clock() { return Clock.system(ZoneId.of("Asia/Seoul")); }
    }

    @Autowired MockMvc mvc;
    @Autowired JwtTokenProvider jwt;
    @Autowired HashIdsUtils hashIds;
    @Autowired JsonMapper json;
    @MockitoBean UsersRepository users;
    @MockitoBean MatchingPeriodProvider matchingPeriodProvider;
    @MockitoBean AccessTokenAuthenticationService accessTokens;
    @MockitoBean ReportRepository reports;
    @MockitoBean UserDetailsRepository details;
    @MockitoBean UserPreferencesRepository preferences;
    @MockitoBean MatchingConfigRepository matchingConfig;
    @MockitoBean CertificationRepository certifications;

    private Users reporter;
    private Users reported;
    private String userToken;
    private String adminToken;

    @BeforeEach void setup() {
        reporter = account(1L, UserRole.USER);
        reported = account(2L, UserRole.USER);
        var admin = account(3L, UserRole.ADMIN);
        when(users.findById(1L)).thenReturn(Optional.of(reporter));
        when(users.findById(2L)).thenReturn(Optional.of(reported));
        when(users.findById(3L)).thenReturn(Optional.of(admin));
        userToken = token(1L, UserRole.USER);
        adminToken = token(3L, UserRole.ADMIN);
    }

    private Users account(Long id, UserRole role) {
        var user = mock(Users.class);
        when(user.getId()).thenReturn(id);
        when(user.getRole()).thenReturn(role);
        when(user.getStatus()).thenReturn(UserStatus.ACTIVE);
        return user;
    }

    private String token(Long id, UserRole role) {
        String raw = jwt.createAccessToken(hashIds.encode(id), role.name(), "a0000000-0000-0000-0000-000000000001");
        when(accessTokens.authenticate(raw)).thenReturn(new AccessTokenAuthenticationService.AuthenticatedAccessToken(id, role, UUID.fromString("a0000000-0000-0000-0000-000000000001"), Instant.now().plusSeconds(60), OnboardingStage.COMPLETE));
        return "Bearer " + raw;
    }

    private String validBody() {
        return "{\"sourceType\":\"CHAT\",\"reason\":\"  반복적인 욕설  \"}";
    }

    @Test void createsReportUsingJwtReporterAndDecodedTarget() throws Exception {
        mvc.perform(post("/api/users/{id}/reports", hashIds.encode(2L))
                        .header("Authorization", userToken).contentType(MediaType.APPLICATION_JSON).content(validBody()))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.code").value("CREATED"));
        var saved = ArgumentCaptor.forClass(Report.class);
        verify(reports).save(saved.capture());
        assertThat(saved.getValue().getReporter()).isSameAs(reporter);
        assertThat(saved.getValue().getReported()).isSameAs(reported);
        assertThat(saved.getValue().getSourceType()).isEqualTo("CHAT");
        assertThat(saved.getValue().getReason()).isEqualTo("반복적인 욕설");
    }

    @Test void rejectsSelfAndMissingTargetWithoutSaving() throws Exception {
        mvc.perform(post("/api/users/{id}/reports", hashIds.encode(1L))
                        .header("Authorization", userToken).contentType(MediaType.APPLICATION_JSON).content(validBody()))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/users/{id}/reports", hashIds.encode(99L))
                        .header("Authorization", userToken).contentType(MediaType.APPLICATION_JSON).content(validBody()))
                .andExpect(status().isNotFound());
        verifyNoInteractions(reports);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{}", "{\"sourceType\":\"CHAT\",\"reason\":\"   \"}",
            "{\"sourceType\":\"chat\",\"reason\":\"사유\"}",
            "{\"sourceType\":\"   \",\"reason\":\"사유\"}",
            "{\"sourceType\":\"AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA\",\"reason\":\"사유\"}", "{"
    })
    void rejectsInvalidBody(String body) throws Exception {
        mvc.perform(post("/api/users/{id}/reports", hashIds.encode(2L))
                        .header("Authorization", userToken).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(reports);
    }

    @Test void acceptsCustomUppercaseSourceType() throws Exception {
        mvc.perform(post("/api/users/{id}/reports", hashIds.encode(2L))
                        .header("Authorization", userToken).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"sourceType\":\"GROUP_CHAT\",\"reason\":\"욕설\"}"))
                .andExpect(status().isCreated());
        var saved = ArgumentCaptor.forClass(Report.class);
        verify(reports).save(saved.capture());
        assertThat(saved.getValue().getSourceType()).isEqualTo("GROUP_CHAT");
    }

    @Test void rejectsOversizedReason() throws Exception {
        String body = json.writeValueAsString(java.util.Map.of("sourceType", "PROFILE", "reason", "가".repeat(2001)));
        mvc.perform(post("/api/users/{id}/reports", hashIds.encode(2L))
                        .header("Authorization", userToken).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(reports);
    }

    @Test void requiresAuthenticationOnAllEndpoints() throws Exception {
        mvc.perform(post("/api/users/{id}/reports", hashIds.encode(2L))
                        .contentType(MediaType.APPLICATION_JSON).content(validBody())).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/admin/reports")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/admin/reports/{id}", hashIds.encode(10L))).andExpect(status().isUnauthorized());
        verifyNoInteractions(reports);
    }

    @Test void deniesOrdinaryUserAccessToAdminEndpoints() throws Exception {
        mvc.perform(get("/api/admin/reports").header("Authorization", userToken)).andExpect(status().isForbidden());
        mvc.perform(get("/api/admin/reports/{id}", hashIds.encode(10L)).header("Authorization", userToken))
                .andExpect(status().isForbidden());
        verifyNoInteractions(reports);
    }

    private ReportRepository.ReportView reportView() {
        var report = mock(ReportRepository.ReportView.class);
        when(report.getReportId()).thenReturn(10L);
        when(report.getReporterId()).thenReturn(1L);
        when(report.getReporterNickname()).thenReturn("신고자");
        when(report.getReportedId()).thenReturn(2L);
        when(report.getReportedNickname()).thenReturn("대상");
        when(report.getSourceType()).thenReturn("CHAT");
        when(report.getReason()).thenReturn("신고 사유");
        when(report.getCreatedAt()).thenReturn(LocalDateTime.of(2026, 11, 15, 12, 0));
        when(report.getReporterStatus()).thenReturn(UserStatus.ACTIVE);
        when(report.getReportedStatus()).thenReturn(UserStatus.ACTIVE);
        when(report.getStatus()).thenReturn(ReportStatus.PENDING);
        return report;
    }

    @Test void rejectsReportingAdmin() throws Exception {
        mvc.perform(post("/api/users/{id}/reports", hashIds.encode(3L)).header("Authorization", userToken)
                .contentType(MediaType.APPLICATION_JSON).content(validBody())).andExpect(status().isForbidden());
    }

    @Test void rejectsDuplicateReportWithinTenMinutes() throws Exception {
        when(reports.existsByReporter_IdAndReported_IdAndCreatedAtAfter(eq(1L), eq(2L), any())).thenReturn(true);
        mvc.perform(post("/api/users/{id}/reports", hashIds.encode(2L)).header("Authorization", userToken)
                .contentType(MediaType.APPLICATION_JSON).content(validBody())).andExpect(status().isConflict());
    }

    @Test void rejectsHourlyReportLimitExceeded() throws Exception {
        when(reports.countByReporter_IdAndCreatedAtAfter(eq(1L), any())).thenReturn(10L);
        mvc.perform(post("/api/users/{id}/reports", hashIds.encode(2L)).header("Authorization", userToken)
                .contentType(MediaType.APPLICATION_JSON).content(validBody())).andExpect(status().isTooManyRequests());
    }

    @Test void adminCanReviewReportAndOrdinaryUserIsForbidden() throws Exception {
        Report report = mock(Report.class);
        when(report.getId()).thenReturn(10L); when(report.getReporter()).thenReturn(reporter); when(report.getReported()).thenReturn(reported);
        when(report.getSourceType()).thenReturn("CHAT"); when(report.getReason()).thenReturn("reason");
        when(report.getCreatedAt()).thenReturn(LocalDateTime.now()); when(report.getStatus()).thenReturn(ReportStatus.ACTION_TAKEN);
        when(reports.findById(10L)).thenReturn(Optional.of(report));
        mvc.perform(patch("/api/admin/reports/{id}", hashIds.encode(10L)).header("Authorization", adminToken)
                .contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"ACTION_TAKEN\",\"adminNote\":\"7일 정지\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("ACTION_TAKEN"));
        mvc.perform(patch("/api/admin/reports/{id}", hashIds.encode(10L)).header("Authorization", userToken)
                .contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"ACTION_TAKEN\"}"))
                .andExpect(status().isForbidden());
    }

    @Test void adminListAndDetailEncodeAllIds() throws Exception {
        var report = reportView();
        when(reports.findReports(null, null, null, PageRequest.of(0, 20)))
                .thenReturn(new PageImpl<>(List.of(report), PageRequest.of(0, 20), 1));
        when(reports.findReport(10L)).thenReturn(Optional.of(report));
        mvc.perform(get("/api/admin/reports").header("Authorization", adminToken))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.totalElements").value(1))
                .andExpect(jsonPath("$.data.content[0].reportId").value(hashIds.encode(10L)))
                .andExpect(jsonPath("$.data.content[0].reporterId").value(hashIds.encode(1L)))
                .andExpect(jsonPath("$.data.content[0].reportedId").value(hashIds.encode(2L)));
        mvc.perform(get("/api/admin/reports/{id}", hashIds.encode(10L)).header("Authorization", adminToken))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.reason").value("신고 사유"))
                .andExpect(jsonPath("$.data.reportId").value(hashIds.encode(10L)));
    }

    @Test void adminCanReadEmptyListAndMissingReportReturns404() throws Exception {
        when(reports.findReports(null, null, null, PageRequest.of(0, 20)))
                .thenReturn(new PageImpl<>(List.of(), PageRequest.of(0, 20), 0));
        mvc.perform(get("/api/admin/reports").header("Authorization", adminToken))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.content").isEmpty());
        mvc.perform(get("/api/admin/reports/{id}", hashIds.encode(99L)).header("Authorization", adminToken))
                .andExpect(status().isNotFound());
    }

    @Test void rejectsBadHashidsAndPages() throws Exception {
        mvc.perform(post("/api/users/!/reports").header("Authorization", userToken)
                        .contentType(MediaType.APPLICATION_JSON).content(validBody())).andExpect(status().isBadRequest());
        for (String query : List.of("?page=-1", "?size=0", "?size=101", "?page=oops", "?page=2147483647&size=20")) {
            mvc.perform(get("/api/admin/reports" + query).header("Authorization", adminToken))
                    .andExpect(status().isBadRequest());
        }
        verifyNoInteractions(reports);
    }
}
