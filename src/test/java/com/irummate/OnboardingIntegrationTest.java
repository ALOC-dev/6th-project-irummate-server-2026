package com.irummate;

import com.irummate.domain.auth.dto.KakaoTokenResponseDto;
import com.irummate.domain.auth.dto.KakaoUserInfoResponseDto;
import com.irummate.domain.auth.service.AppleCredentialService;
import com.irummate.domain.auth.service.AppleOAuthClient;
import com.irummate.domain.auth.service.AppleTokenVerifier;
import com.irummate.global.s3.PresignedUrlResponse;
import com.irummate.global.s3.S3Utils;
import com.irummate.global.util.SemesterUtils;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.web.client.RestTemplate;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class OnboardingIntegrationTest extends SecurityIntegrationSupport {
    @MockitoBean(name = "kakaoRestTemplate") RestTemplate kakao;
    @MockitoBean AppleTokenVerifier appleVerifier;
    @MockitoBean AppleOAuthClient appleClient;
    @MockitoBean AppleCredentialService appleCredentials;
    @MockitoBean S3Utils storage;

    private static final String TERMS = """
            {"termsOfService":{"agreed":true,"documentVersion":"2.0"},
             "profileCollection":{"agreed":true,"documentVersion":"2.0"}}
            """;
    private static final String DETAILS = """
            {"realName":"Member","studentId":"20260001","age":20,
             "gender":"MALE","department":"Engineering","phoneNumber":"010-1111-2222"}
            """;
    private static final String NICKNAME = "{\"nickname\":\"TestMate\"}";
    private static final String PHOTO = "{\"fileName\":\"test.jpg\",\"contentType\":\"image/jpeg\",\"fileSize\":1024}";
    private static final String PRESIGN = "/api/certifications/presigned-url";

    private String recruitmentBody() {
        return """
                {"category":"MEAL","title":"test","activityAt":"%s","maxParticipants":2}
                """.formatted(LocalDateTime.now(ZoneId.of("Asia/Seoul")).plusDays(1).withNano(0));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void signupWithOrWithoutCertificationUsesTheSameAccessToken(boolean submitPhoto) throws Exception {
        when(kakao.postForObject(anyString(), any(), eq(KakaoTokenResponseDto.class)))
                .thenReturn(json.readValue("{\"access_token\":\"test\"}", KakaoTokenResponseDto.class));
        when(kakao.exchange(anyString(), eq(HttpMethod.GET), any(HttpEntity.class), eq(KakaoUserInfoResponseDto.class)))
                .thenReturn(ResponseEntity.ok(json.readValue("{\"id\":12345}", KakaoUserInfoResponseDto.class)));
        var login = request("GET", "/api/auth/kakao/callback?code=local&ageConfirmed=true&ageDocumentVersion=1.0", null, null);
        assertEquals(200, login.statusCode(), login.body());
        var token = json.readTree(login.body()).path("data").path("accessToken").asString();
        String post = recruitmentBody();
        assertEquals(200, request("GET", "/api/privacy/consents/me", token, null).statusCode());
        assertCode(403, "PROFILE_CONSENT_REQUIRED", jsonRequest("POST", "/api/recruitments", token, post));
        assertCode(403, "PROFILE_CONSENT_REQUIRED", jsonRequest("PATCH", "/api/users/me", token, NICKNAME));
        assertCode(403, "PROFILE_CONSENT_REQUIRED", jsonRequest("POST", PRESIGN, token, PHOTO));
        assertEquals(204, jsonRequest("POST", "/api/privacy/consents/onboarding", token, TERMS).statusCode());
        assertCode(403, "USER_DETAILS_REQUIRED", jsonRequest("POST", "/api/recruitments", token, post));
        assertCode(403, "USER_DETAILS_REQUIRED", jsonRequest("PATCH", "/api/users/me", token, NICKNAME));
        assertEquals(201, jsonRequest("POST", "/api/users/details", token, DETAILS).statusCode());
        assertCode(403, "NICKNAME_REQUIRED", jsonRequest("POST", "/api/recruitments", token, post));
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM recruitments", Integer.class));
        verifyNoInteractions(storage);

        if (submitPhoto) {
            long id = jdbc.queryForObject("SELECT id FROM users WHERE oauth_id='12345'", Long.class);
            String dir = "certifications/" + SemesterUtils.currentSemester() + "/" + id;
            String key = dir + "/example.jpg";
            when(storage.createUploadUrl("test.jpg", "image/jpeg", dir, 1024L))
                    .thenReturn(new PresignedUrlResponse("https://example.invalid/upload", key, "unused"));
            String scope = SemesterUtils.currentSemester();
            assertEquals(204, jsonRequest("PUT", "/api/privacy/consents/CERTIFICATION_COLLECTION", token,
                    "{\"action\":\"AGREE\",\"documentVersion\":\"1.0\",\"scopeRef\":\"" + scope + "\"}").statusCode());
            assertEquals(200, jsonRequest("POST", PRESIGN, token, PHOTO).statusCode());
            assertEquals(201, jsonRequest("POST", "/api/certifications", token,
                    "{\"imageKey\":\"" + key + "\"}").statusCode());
            verify(storage).validateUploadedImage(key);
        }

        assertEquals(200, jsonRequest("PATCH", "/api/users/me", token, NICKNAME).statusCode());
        var status = json.readTree(request("GET", "/api/auth/status", token, null).body()).path("data").path("user");
        assertEquals("TestMate", status.path("nickname").asString());
        assertTrue(status.path("detailsCompleted").asBoolean());
        assertEquals(submitPhoto ? "PENDING" : "NONE", status.path("certificationStatus").asString());
        var created = jsonRequest("POST", "/api/recruitments", token, post);
        assertEquals(201, created.statusCode(), created.body());
        assertEquals(200, request("GET", "/api/chat/rooms", token, null).statusCode());
        assertCode(403, "CERTIFICATION_REQUIRED", request("GET", "/api/matching/status", token, null));
    }

    @Test
    void appleMemberCanResumeSignupAfterLoggingInAgain() throws Exception {
        var claims = new AppleTokenVerifier.AppleClaims("apple-member", null);
        when(appleVerifier.verify("id-token", "nonce")).thenReturn(claims);
        when(appleClient.exchange("code")).thenReturn(new AppleOAuthClient.TokenResponse("exchanged", "refresh"));
        when(appleVerifier.verifyClaims("exchanged", "nonce")).thenReturn(claims);
        String first = appleLogin();
        assertCode(403, "PROFILE_CONSENT_REQUIRED", request("GET", "/api/recruitments", first, null));
        assertEquals(204, jsonRequest("POST", "/api/privacy/consents/onboarding", first, TERMS).statusCode());
        assertEquals(201, jsonRequest("POST", "/api/users/details", first, DETAILS).statusCode());

        String resumed = appleLogin();
        assertCode(403, "NICKNAME_REQUIRED", request("GET", "/api/recruitments", resumed, null));
        assertEquals(200, jsonRequest("PATCH", "/api/users/me", resumed, NICKNAME).statusCode());
        assertEquals(200, request("GET", "/api/recruitments", resumed, null).statusCode());
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM users WHERE provider='APPLE'", Integer.class));
    }

    @Test
    void rejectsSocialLoginBeforeExchangeWithoutAgeConfirmation() throws Exception {
        assertCode(403, "AGE_CONFIRMATION_REQUIRED",
                request("GET", "/api/auth/kakao/callback?code=local", null, null));
        assertCode(403, "AGE_CONFIRMATION_REQUIRED", jsonRequest("POST", "/api/auth/apple/login", null, """
                {"identityToken":"id-token","authorizationCode":"code","nonce":"nonce","ageConfirmed":false}
                """));
    }

    private String appleLogin() throws Exception {
        var result = jsonRequest("POST", "/api/auth/apple/login", null, """
                {"ageConfirmed":true,"ageDocumentVersion":"1.0","identityToken":"id-token","authorizationCode":"code","nonce":"nonce"}
                """);
        assertEquals(200, result.statusCode(), result.body());
        return json.readTree(result.body()).path("data").path("accessToken").asString();
    }

    @Test
    void incompleteMemberCannotAccessMemberFeaturesButCanLeave() throws Exception {
        String token = access(ALICE, aliceSession);
        for (String path : new String[]{"/recruitments", "/recruitments/bookmarks/me",
                "/recruitments/participations/me", "/chat/rooms", "/chat/rooms/" + roomId + "/messages",
                "/notifications", "/notifications/preferences", "/matching/config", "/matching/status",
                "/surveys/me", "/dormitory-schedules?from=2026-11-01&to=2026-11-30"}) {
            assertCode(403, "PROFILE_CONSENT_REQUIRED", request("GET", "/api" + path, token, null));
        }
        String device = "/api/push-tokens/" + UUID.randomUUID();
        assertCode(403, "PROFILE_CONSENT_REQUIRED", jsonRequest("PUT", device, token,
                "{\"token\":\"test\",\"platform\":\"IOS\"}"));
        assertEquals(200, request("DELETE", device, token, null).statusCode());
        assertEquals(200, request("GET", "/api/users/blocks", token, null).statusCode());
        assertEquals(200, request("GET", "/api/users/me", token, null).statusCode());
        assertEquals(200, request("GET", "/api/certifications/me", token, null).statusCode());
        assertEquals(200, request("DELETE", "/api/users/me", token, null).statusCode());
        assertEquals(401, request("GET", "/api/users/me", token, null).statusCode());
    }

    @Test
    void existingProfileWithoutTermsCannotPostUntilConsentIsRecorded() throws Exception {
        addDetails(ALICE);
        String token = access(ALICE, aliceSession);
        String post = recruitmentBody();
        assertCode(403, "PROFILE_CONSENT_REQUIRED", jsonRequest("POST", "/api/recruitments", token, post));
        assertEquals(204, jsonRequest("POST", "/api/privacy/consents/onboarding", token, TERMS).statusCode());
        jdbc.update("UPDATE privacy_consents SET terms_of_service_status='NOT_DECIDED', "
                + "terms_of_service_document_version=NULL, terms_of_service_updated_at=NULL WHERE user_id=?", ALICE);
        assertCode(403, "TERMS_CONSENT_REQUIRED", jsonRequest("POST", "/api/recruitments", token, post));
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM recruitments", Integer.class));
        assertEquals(204, jsonRequest("PUT", "/api/privacy/consents/TERMS_OF_SERVICE", token,
                "{\"action\":\"AGREE\",\"documentVersion\":\"2.0\"}").statusCode());
        assertEquals(201, jsonRequest("POST", "/api/recruitments", token, post).statusCode());
    }

    @Test
    void incompleteAccountCanRefreshAndLogoutButCannotUseMemberFeatures() throws Exception {
        var refreshed = request("POST", "/api/auth/refresh", null, "refreshToken=alice-refresh");
        assertEquals(200, refreshed.statusCode(), refreshed.body());
        String token = json.readTree(refreshed.body()).path("data").path("accessToken").asString();
        assertEquals(200, request("GET", "/api/auth/status", token, null).statusCode());
        assertCode(403, "PROFILE_CONSENT_REQUIRED", request("GET", "/api/recruitments", token, null));
        String cookie = refreshed.headers().firstValue("Set-Cookie").orElseThrow().split(";", 2)[0];
        assertEquals(200, request("POST", "/api/auth/logout", null, cookie).statusCode());
        assertEquals(401, request("GET", "/api/recruitments", token, null).statusCode());
    }

    @Test
    void existingUserCanRenewOutdatedConsentWithoutAnotherLogin() throws Exception {
        completeOnboarding(ALICE);
        String token = access(ALICE, aliceSession);
        jdbc.update("UPDATE privacy_consents SET terms_of_service_document_version='0.9' WHERE user_id=?", ALICE);
        assertCode(403, "TERMS_CONSENT_REQUIRED", request("GET", "/api/notifications", token, null));
        assertEquals(204, jsonRequest("PUT", "/api/privacy/consents/TERMS_OF_SERVICE", token,
                "{\"action\":\"AGREE\",\"documentVersion\":\"2.0\"}").statusCode());
        assertEquals(200, request("GET", "/api/notifications", token, null).statusCode());
        jdbc.update("UPDATE privacy_consents SET profile_collection_status='WITHDRAWN' WHERE user_id=?", ALICE);
        assertCode(403, "PROFILE_CONSENT_REQUIRED", request("GET", "/api/notifications", token, null));
    }

    @Test
    void adminUsesExistingRolePermissionsWithoutStudentOnboarding() throws Exception {
        jdbc.update("UPDATE users SET role='ADMIN', nickname=NULL WHERE id=?", ALICE);
        String token = access(ALICE, aliceSession);
        assertEquals(200, request("GET", "/api/notifications", token, null).statusCode());
        assertEquals(200, request("GET", "/api/admin/users", token, null).statusCode());
        assertCode(403, "FORBIDDEN", request("GET", "/api/matching/status", token, null));
    }
}
