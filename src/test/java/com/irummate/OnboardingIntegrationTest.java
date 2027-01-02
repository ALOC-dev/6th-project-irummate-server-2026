package com.irummate;

import com.irummate.domain.auth.dto.KakaoTokenResponseDto;
import com.irummate.domain.auth.dto.KakaoUserInfoResponseDto;
import com.irummate.domain.auth.scheduler.PendingSignupCleanupScheduler;
import com.irummate.domain.auth.service.AppleOAuthClient;
import com.irummate.domain.auth.service.AppleTokenVerifier;
import com.irummate.domain.matching.dto.MatchingPeriod;
import com.irummate.domain.matching.service.MatchingPeriodProvider;
import com.irummate.global.s3.PresignedUrlResponse;
import com.irummate.global.s3.S3Utils;
import com.irummate.global.util.SemesterUtils;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.web.client.RestTemplate;

import java.net.http.HttpResponse;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@TestPropertySource(properties = {"apple.client-id=test.apple",
        "apple.token-encryption-key=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="})
class OnboardingIntegrationTest extends SecurityIntegrationSupport {
    @MockitoBean(name = "kakaoRestTemplate") RestTemplate kakao;
    @MockitoBean AppleTokenVerifier appleVerifier;
    @MockitoBean AppleOAuthClient appleClient;
    @Autowired PendingSignupCleanupScheduler cleanup;
    @MockitoBean S3Utils storage;
    @MockitoBean MatchingPeriodProvider periods;

    @org.junit.jupiter.api.BeforeEach
    void openMatchingPeriod() {
        jdbc.update("DELETE FROM pending_signups");
        jdbc.update("DELETE FROM apple_credentials");
        var now = LocalDateTime.now(ZoneId.of("Asia/Seoul"));
        when(periods.getRequired()).thenReturn(new MatchingPeriod(now.minusDays(2), now.minusDays(1), now.plusDays(1)));
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void statusKeepsOnlyConfirmedIdentityAfterEitherCertificationWithdrawalAndHidesBlockedPair(
            boolean withdrawMine) throws Exception {
        completeOnboarding(ALICE);
        completeOnboarding(BOB);
        String alice = access(ALICE, aliceSession);
        String bob = access(BOB, bobSession);
        String semester = SemesterUtils.currentSemester();
        String consent = "/api/privacy/consents/CERTIFICATION_COLLECTION";
        for (String token : new String[]{alice, bob}) {
            assertEquals(204, jsonRequest("PUT", consent, token, """
                    {"action":"AGREE","documentVersion":"1.0","scopeRef":"%s"}
                    """.formatted(semester)).statusCode());
        }
        jdbc.update("""
                INSERT INTO certifications(user_id, semester, certification_status, created_at, expires_at)
                VALUES (?, ?, 'APPROVED', now(), now() + interval '1 day'),
                       (?, ?, 'APPROVED', now(), now() + interval '1 day')
                """, ALICE, semester, BOB, semester);
        jdbc.update("UPDATE users SET profile_image_url = 'profile-avatar-1.png' WHERE id = ?", BOB);
        jdbc.update("""
                INSERT INTO privacy_consent_history(user_id, consent_type, action, document_version, created_at, scope_key)
                SELECT id, t.kind, 'AGREE', '1.0', now(), ?
                FROM users CROSS JOIN (VALUES ('SURVEY_COLLECTION'), ('MATCH_PROFILE_PROVISION')) t(kind)
                WHERE id IN (?, ?)
                """, semester, ALICE, BOB);
        jdbc.update("""
                UPDATE match_requests SET user_low_status = 'FINAL_CONFIRMED', user_high_status = 'FINAL_CONFIRMED',
                    pair_ref = gen_random_uuid(), contact_revision = 1, confirmed_semester = ?
                WHERE user_low_id = ? AND user_high_id = ?
                """, semester, ALICE, BOB);
        String actor = withdrawMine ? alice : bob;
        var list = json.readTree(request("GET", "/api/privacy/consents/me", actor, null).body()).path("data").path("consents");
        long decision = 0;
        for (var entry : list) {
            if (entry.path("type").asString().equals("CERTIFICATION_COLLECTION")) {
                decision = entry.path("decisionId").asLong();
            }
        }
        assertTrue(decision > 0);
        assertEquals(204, jsonRequest("PUT", consent, actor, """
                {"action":"WITHDRAW","scopeRef":"%s","expectedDecisionId":%d}
                """.formatted(semester, decision)).statusCode());

        var response = request("GET", "/api/matching/status", alice, null);
        assertEquals(200, response.statusCode(), response.body());
        var cards = json.readTree(response.body()).path("data");
        assertEquals(1, cards.size());
        var card = cards.get(0);
        assertEquals("FINAL_CONFIRMED", card.path("matchStatus").asString());
        assertEquals(hashIds.encode(BOB), card.path("userId").asString());
        assertEquals("user-" + BOB, card.path("name").asString());
        for (String field : new String[]{"imageUrl", "matchDate", "age", "gender", "department", "introduce",
                "smokingStatus", "matchPercentage"}) {
            assertTrue(card.path(field).isMissingNode() || card.path(field).isNull(), field);
        }
        assertEquals(0, card.path("preferredAnswers").size());
        if (withdrawMine) {
            assertCode(403, "CERTIFICATION_REQUIRED", request("POST", "/api/matching/match", alice, null));
            assertCode(403, "CERTIFICATION_REQUIRED",
                    request("GET", "/api/matching/requests/" + hashIds.encode(BOB) + "/contact", alice, null));
        }
        jdbc.update("INSERT INTO user_blocks(blocker_id, blocked_id, created_at) VALUES (?, ?, now())",
                withdrawMine ? ALICE : BOB, withdrawMine ? BOB : ALICE);
        var blocked = request("GET", "/api/matching/status", alice, null);
        if (withdrawMine) assertCode(403, "CERTIFICATION_REQUIRED", blocked);
        assertFalse(blocked.body().contains(hashIds.encode(BOB)));
        if (!withdrawMine) {
            assertEquals(200, blocked.statusCode(), blocked.body());
            assertEquals(0, json.readTree(blocked.body()).path("size").asInt());
        }
    }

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
        String signupToken = startKakaoSignup();
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM users WHERE oauth_id='12345'", Integer.class));
        assertEquals(401, request("GET", "/api/users/me", signupToken, null).statusCode());
        String token = signup(signupToken);
        assertCode(400, "INVALID_SIGNUP_TOKEN", jsonRequest("POST", SIGNUP, null, signupBody(signupToken)));
        assertEquals(2, jdbc.queryForObject("SELECT count(*) FROM privacy_consent_history", Integer.class));
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM pending_signups", Integer.class));
        String post = recruitmentBody();
        assertEquals(200, request("GET", "/api/privacy/consents/me", token, null).statusCode());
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

    private static final String SIGNUP = "/api/auth/signup";
    private static final String CONFIRM_AGE = "/api/users/me/age-confirmation";
    private static final String AGE = """
            {"ageConfirmed":true,"ageDocumentVersion":"1.0"}
            """;

    private String signupBody(String signupToken) {
        return """
                {"signupToken":"%s","ageConfirmed":true,"ageDocumentVersion":"1.0",
                 "termsOfService":{"agreed":true,"documentVersion":"2.0"},
                 "profileCollection":{"agreed":true,"documentVersion":"2.0"}}
                """.formatted(signupToken);
    }

    private String startKakaoSignup() throws Exception {
        when(kakao.postForEntity(anyString(), any(), eq(KakaoTokenResponseDto.class)))
                .thenReturn(ResponseEntity.ok(json.readValue("{\"access_token\":\"test\"}", KakaoTokenResponseDto.class)));
        when(kakao.exchange(anyString(), eq(HttpMethod.GET), any(HttpEntity.class), eq(KakaoUserInfoResponseDto.class)))
                .thenReturn(ResponseEntity.ok(json.readValue("{\"id\":12345}", KakaoUserInfoResponseDto.class)));
        return signupToken(request("GET", "/api/auth/kakao/callback?code=local", null, null));
    }

    private HttpResponse<String> appleLogin() throws Exception {
        var claims = new AppleTokenVerifier.AppleClaims("apple-member", "apple@example.invalid");
        when(appleVerifier.verify("id-token", "nonce")).thenReturn(claims);
        when(appleClient.exchange("code")).thenReturn(new AppleOAuthClient.TokenResponse("exchanged", "refresh"));
        when(appleVerifier.verifyClaims("exchanged", "nonce")).thenReturn(claims);
        return jsonRequest("POST", "/api/auth/apple/login", null, """
                {"identityToken":"id-token","authorizationCode":"code","nonce":"nonce"}
                """);
    }

    private String signupToken(HttpResponse<String> response) throws Exception {
        assertEquals(200, response.statusCode(), response.body());
        assertTrue(response.headers().firstValue("Set-Cookie").isEmpty());
        var data = json.readTree(response.body()).path("data");
        assertEquals("SIGNUP_REQUIRED", data.path("status").asString());
        assertTrue(data.path("accessToken").isMissingNode());
        assertEquals(600, data.path("expiresIn").asInt());
        return data.path("signupToken").asString();
    }

    private String signup(String token) throws Exception {
        return accessToken(jsonRequest("POST", SIGNUP, null, signupBody(token)), true);
    }

    private String accessToken(HttpResponse<String> response, boolean isNew) throws Exception {
        assertEquals(200, response.statusCode(), response.body());
        assertTrue(response.headers().firstValue("Set-Cookie").orElseThrow().contains("HttpOnly"));
        var data = json.readTree(response.body()).path("data");
        assertEquals("LOGIN_SUCCESS", data.path("status").asString());
        assertTrue(data.path("signupToken").isMissingNode());
        assertEquals(isNew, data.path("isNewUser").asBoolean());
        return data.path("accessToken").asString();
    }

    @Test
    void appleMemberCanResumeSignupAfterLoggingInAgain() throws Exception {
        String token = signupToken(appleLogin());
        String encrypted = jdbc.queryForObject("SELECT apple_refresh_token_encrypted FROM pending_signups", String.class);
        assertNotEquals("refresh", encrypted);
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM apple_credentials", Integer.class));
        String first = signup(token);
        assertEquals(encrypted, jdbc.queryForObject("SELECT encrypted_refresh_token FROM apple_credentials", String.class));
        assertEquals(201, jsonRequest("POST", "/api/users/details", first, DETAILS).statusCode());

        String resumed = accessToken(appleLogin(), false);
        assertCode(403, "NICKNAME_REQUIRED", request("GET", "/api/recruitments", resumed, null));
        assertEquals(200, jsonRequest("PATCH", "/api/users/me", resumed, NICKNAME).statusCode());
        assertEquals(200, request("GET", "/api/recruitments", resumed, null).statusCode());
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM users WHERE provider='APPLE'", Integer.class));
    }

    @Test
    void signupRequiresCurrentAgreementsAndOnlyOneConcurrentRequestCanConsumeToken() throws Exception {
        String old = startKakaoSignup();
        String token = startKakaoSignup();
        assertNotEquals(old, token);
        assertCode(400, "INVALID_SIGNUP_TOKEN", jsonRequest("POST", SIGNUP, null, signupBody(old)));
        String body = signupBody(token);
        assertCode(403, "AGE_CONFIRMATION_REQUIRED", jsonRequest("POST", SIGNUP, null, body.replaceFirst("true", "false")));
        assertCode(409, "CONSENT_VERSION_CONFLICT", jsonRequest("POST", SIGNUP, null, body.replace("2.0", "1.0")));
        assertCode(403, "TERMS_CONSENT_REQUIRED", jsonRequest("POST", SIGNUP, null,
                body.replaceFirst("\"agreed\":true", "\"agreed\":false")));
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM users WHERE oauth_id='12345'", Integer.class));
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM privacy_consent_history", Integer.class));

        var req = buildRequest("POST", SIGNUP, null, body);
        var one = http.sendAsync(req, HttpResponse.BodyHandlers.ofString());
        var two = http.sendAsync(req, HttpResponse.BodyHandlers.ofString());
        var first = one.get();
        var second = two.get();
        accessToken(first.statusCode() == 200 ? first : second, true);
        assertCode(400, "INVALID_SIGNUP_TOKEN", first.statusCode() == 200 ? second : first);
        assertEquals(1, jdbc.queryForObject("""
                SELECT count(*) FROM login_sessions s JOIN users u ON u.id=s.user_id WHERE u.oauth_id='12345'
                """, Integer.class));
    }

    @Test
    void existingMemberConfirmsAgeOnceAndCanReuseSession() throws Exception {
        signup(startKakaoSignup());
        jdbc.update("UPDATE users SET age_confirmed_at=NULL, age_document_version=NULL WHERE oauth_id='12345'");
        String token = accessToken(request("GET", "/api/auth/kakao/callback?code=local", null, null), false);
        assertEquals("AGE_CONFIRMATION", stage(token));
        assertCode(403, "AGE_CONFIRMATION_REQUIRED", request("GET", "/api/recruitments", token, null));
        assertCode(403, "AGE_CONFIRMATION_REQUIRED", request("GET", "/api/users/me", token, null));
        assertEquals(401, jsonRequest("PUT", CONFIRM_AGE, null, AGE).statusCode());
        assertCode(409, "CONSENT_VERSION_CONFLICT", jsonRequest("PUT", CONFIRM_AGE, token, AGE.replace("1.0", "0.9")));
        assertEquals(204, jsonRequest("PUT", CONFIRM_AGE, token, AGE).statusCode());
        assertEquals("DETAILS", stage(token));
        String sql = "SELECT age_confirmed_at FROM users WHERE oauth_id='12345'";
        var confirmedAt = jdbc.queryForObject(sql, java.sql.Timestamp.class);
        assertNotNull(confirmedAt);
        assertEquals(204, jsonRequest("PUT", CONFIRM_AGE, token, AGE).statusCode());
        assertEquals(confirmedAt, jdbc.queryForObject(sql, java.sql.Timestamp.class));
        assertEquals(200, request("DELETE", "/api/users/me", token, null).statusCode());
        signup(startKakaoSignup());
    }

    private String stage(String token) throws Exception {
        return json.readTree(request("GET", "/api/auth/status", token, null).body())
                .path("data").path("user").path("onboardingStage").asString();
    }

    @Test
    void expiredOrCancelledSignupCannotBeUsedAndAppleRevocationIsRetried() throws Exception {
        String expired = startKakaoSignup();
        jdbc.update("UPDATE pending_signups SET expires_at=now() - interval '1 second'");
        assertCode(400, "INVALID_SIGNUP_TOKEN", jsonRequest("POST", SIGNUP, null, signupBody(expired)));
        String apple = signupToken(appleLogin());
        assertEquals(204, jsonRequest("POST", SIGNUP + "/cancel", null,
                "{\"signupToken\":\"" + apple + "\"}").statusCode());
        assertCode(400, "INVALID_SIGNUP_TOKEN", jsonRequest("POST", SIGNUP, null, signupBody(apple)));
        doThrow(new IllegalStateException()).doNothing().when(appleClient).revoke("test.apple", "refresh");
        cleanup.cleanup();
        assertEquals(1, jdbc.queryForObject("""
                SELECT count(*) FROM pending_signups WHERE token_hash IS NULL AND email IS NULL
                  AND revocation_retry_at IS NOT NULL
                """, Integer.class));
        jdbc.update("UPDATE pending_signups SET revocation_retry_at=now() - interval '1 second'");
        cleanup.cleanup();
        verify(appleClient, times(2)).revoke("test.apple", "refresh");
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM pending_signups", Integer.class));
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
