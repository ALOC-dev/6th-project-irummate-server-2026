package com.irummate.domain.chatbot.service;

import com.irummate.domain.auth.entity.OnboardingStage;
import com.irummate.domain.chatbot.controller.FaqChatController;
import com.irummate.domain.chatbot.repository.DormitoryFaqRepository;
import com.irummate.domain.chatbot.repository.FaqSearchResult;
import com.irummate.domain.privacy.service.PrivacyConsentService;
import com.irummate.domain.user.entity.UserRole;
import com.irummate.domain.user.entity.UserStatus;
import com.irummate.domain.user.entity.Users;
import com.irummate.domain.user.repository.UsersRepository;
import com.irummate.global.config.SecurityConfig;
import com.irummate.global.config.ValidationConfig;
import com.irummate.global.exception.BusinessException;
import com.irummate.global.exception.ErrorCode;
import com.irummate.global.jwt.JwtAuthenticationFilter;
import com.irummate.global.jwt.JwtProperties;
import com.irummate.global.jwt.JwtTokenProvider;
import com.irummate.global.security.SecurityErrorResponseWriter;
import com.irummate.global.util.HashIdsUtils;
import com.irummate.global.security.AccessTokenAuthenticationService;
import java.time.Instant;
import java.util.UUID;
import com.openai.errors.OpenAIException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(controllers = FaqChatController.class, properties = {
        "spring.config.import=",
        "app.security.allowed-origins=https://test.irummate.com",
        "jwt.secret=faq-chat-test-signing-key-at-least-32-bytes",
        "jwt.access-token-expiration=3600000",
        "hashids.salt=faq-chat-test-salt",
        "hashids.minlength=8",
        "faq.ask.user-minute-limit=100"
})
@EnableConfigurationProperties(JwtProperties.class)
@Import({SecurityConfig.class, SecurityErrorResponseWriter.class, JwtAuthenticationFilter.class,
        JwtTokenProvider.class, HashIdsUtils.class, ValidationConfig.class, FaqChatService.class, FaqQuestionService.class})
class FaqChatControllerTest {
    private static final String PATH = "/api/chatbot/ask";
    private static final String QUESTION = "기숙사 통금 있어?";
    private static final String VALID_BODY = """
            {"question":"기숙사 통금 있어?"}
            """;

    @Autowired private MockMvc mvc;
    @Autowired private JwtTokenProvider tokens;
    @Autowired private HashIdsUtils hashIds;
    @MockitoBean private UsersRepository users;
    @MockitoBean private AccessTokenAuthenticationService accessTokens;
    @MockitoBean private PrivacyConsentService consents;
    @MockitoBean private DormitoryFaqRepository repository;
    @MockitoBean private FaqDailyQuota quota;
    @MockitoSpyBean private FaqChatService chat;
    @MockitoBean private FaqSearchService search;
    @MockitoBean private FaqSelectionService selector;
    @MockitoBean private FaqAnswerService answerService;

    @BeforeEach
    void faqIsReady() {
        when(repository.existsByIsActiveTrueAndEmbeddingIsNotNull()).thenReturn(true);
    }

    @ParameterizedTest
    @EnumSource(UserRole.class)
    void authenticatedRequestRunsOneSearchSelectionAndAnswer(UserRole role) throws Exception {
        var selected = mock(FaqSearchResult.class);
        List<FaqSearchResult> candidates = List.of(mock(FaqSearchResult.class), selected, mock(FaqSearchResult.class));
        when(search.search(eq(QUESTION), any(FaqRequestBudget.class))).thenReturn(candidates);
        when(selector.select(eq(QUESTION), eq(candidates), any(FaqRequestBudget.class))).thenReturn(Optional.of(selected));
        when(answerService.generateAnswer(eq(QUESTION), eq(selected), any(FaqRequestBudget.class)))
                .thenReturn("야간 통행금지 시간은 없습니다.");

        mvc.perform(post(PATH).header(HttpHeaders.AUTHORIZATION, bearer(role))
                        .contentType(MediaType.APPLICATION_JSON).content(VALID_BODY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value(200))
                .andExpect(jsonPath("$.code").value("OK"))
                .andExpect(jsonPath("$.data.answer").value("야간 통행금지 시간은 없습니다."));

        verify(chat).chat(eq(QUESTION), any(FaqRequestBudget.class));
        var order = inOrder(consents, quota, search, selector, answerService);
        order.verify(consents).requireFaqTransferConsent(42L);
        order.verify(quota).reserve(42L);
        order.verify(search).search(eq(QUESTION), any(FaqRequestBudget.class));
        order.verify(selector).select(eq(QUESTION), eq(candidates), any(FaqRequestBudget.class));
        order.verify(answerService).generateAnswer(eq(QUESTION), eq(selected), any(FaqRequestBudget.class));
        verifyNoMoreInteractions(search, selector, answerService);
    }

    @Test
    void missingConsentStopsTheQuestionBeforeSearch() throws Exception {
        doThrow(new BusinessException(ErrorCode.FAQ_OPENAI_TRANSFER_CONSENT_REQUIRED))
                .when(consents).requireFaqTransferConsent(42L);
        mvc.perform(post(PATH).header(HttpHeaders.AUTHORIZATION, bearer(UserRole.USER))
                        .contentType(MediaType.APPLICATION_JSON).content(VALID_BODY))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FAQ_OPENAI_TRANSFER_CONSENT_REQUIRED"));
        verifyNoInteractions(quota, chat, search, selector, answerService);
    }

    @Test
    void rejectsAnonymousAndInvalidTokenBeforeChat() throws Exception {
        when(accessTokens.authenticate("invalid-token")).thenThrow(new BusinessException(ErrorCode.UNAUTHORIZED));
        mvc.perform(post(PATH).contentType(MediaType.APPLICATION_JSON).content(VALID_BODY))
                .andExpect(status().isUnauthorized());
        mvc.perform(post(PATH).header(HttpHeaders.AUTHORIZATION, "Bearer invalid-token")
                        .contentType(MediaType.APPLICATION_JSON).content(VALID_BODY))
                .andExpect(status().isUnauthorized());
        verifyNoInteractions(chat, search, selector, answerService);
    }

    @ParameterizedTest
    @MethodSource("invalidBodies")
    void rejectsInvalidInputBeforeChat(String body) throws Exception {
        mvc.perform(post(PATH).header(HttpHeaders.AUTHORIZATION, bearer(UserRole.USER))
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.code").value("INVALID_INPUT"))
                .andExpect(jsonPath("$.data").doesNotExist());
        verifyNoInteractions(chat, search, selector, answerService);
    }

    static Stream<String> invalidBodies() {
        return Stream.of("{}", "{\"question\":null}", "{\"question\":\"\"}", "{\"question\":\"   \"}",
                "{\"question\":\"" + "가".repeat(501) + "\"}", "{\"question\":", "");
    }

    @Test
    void noneReturnsNormalResponseWithoutGeneration() throws Exception {
        String question = "서울시립대 이번 학기 등록금 얼마야?";
        var candidates = List.of(mock(FaqSearchResult.class));
        when(search.search(eq(question), any(FaqRequestBudget.class))).thenReturn(candidates);
        when(selector.select(eq(question), eq(candidates), any(FaqRequestBudget.class))).thenReturn(Optional.empty());
        mvc.perform(post(PATH).header(HttpHeaders.AUTHORIZATION, bearer(UserRole.USER))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"question\":\"" + question + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.answer").value(FaqChatService.FALLBACK_MESSAGE));
        verify(search).search(eq(question), any(FaqRequestBudget.class));
        verify(selector).select(eq(question), eq(candidates), any(FaqRequestBudget.class));
        verifyNoInteractions(answerService);
        verifyNoMoreInteractions(search, selector);
    }

    @Test
    void preservesSharedBusinessErrorResponse() throws Exception {
        doThrow(new BusinessException(ErrorCode.INVALID_INPUT)).when(chat).chat(eq(QUESTION), any(FaqRequestBudget.class));
        mvc.perform(post(PATH).header(HttpHeaders.AUTHORIZATION, bearer(UserRole.USER))
                        .contentType(MediaType.APPLICATION_JSON).content(VALID_BODY))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_INPUT"))
                .andExpect(jsonPath("$.message").value(ErrorCode.INVALID_INPUT.getMessage()));
        verifyNoInteractions(search, selector, answerService);
    }

    @Test
    void openAiFailureReturnsUnavailableWithoutProviderDetails() throws Exception {
        when(search.search(eq(QUESTION), any(FaqRequestBudget.class))).thenThrow(new OpenAIException("internal provider payload"));
        mvc.perform(post(PATH).header(HttpHeaders.AUTHORIZATION, bearer(UserRole.USER))
                        .contentType(MediaType.APPLICATION_JSON).content(VALID_BODY))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("FAQ_UNAVAILABLE"))
                .andExpect(jsonPath("$.message").value(ErrorCode.FAQ_UNAVAILABLE.getMessage()))
                .andExpect(jsonPath("$.data").doesNotExist())
                .andExpect(jsonPath("$.trace").doesNotExist());
        verifyNoInteractions(selector, answerService);
    }

    private String bearer(UserRole role) {
        long userId = 42L;
        Users user = mock(Users.class);
        when(user.getRole()).thenReturn(role);
        when(user.getStatus()).thenReturn(UserStatus.ACTIVE);
        when(users.findById(userId)).thenReturn(Optional.of(user));
        String token = tokens.createAccessToken(hashIds.encode(userId), role.name(), "faq-test-session");
        when(accessTokens.authenticate(token)).thenReturn(new AccessTokenAuthenticationService.AuthenticatedAccessToken(userId, role, UUID.randomUUID(), Instant.now().plusSeconds(60), OnboardingStage.COMPLETE));
        return "Bearer " + token;
    }

    @Test
    void acceptsExactly500CharactersWithoutExternalCalls() throws Exception {
        String question = "가".repeat(500);
        when(search.search(eq(question), any(FaqRequestBudget.class))).thenReturn(List.of());
        mvc.perform(post(PATH).header(HttpHeaders.AUTHORIZATION, bearer(UserRole.USER))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"question\":\"" + question + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.answer").value(FaqChatService.FALLBACK_MESSAGE));
        verify(search).search(eq(question), any(FaqRequestBudget.class));
        verifyNoInteractions(selector, answerService);
    }

    @Test
    void databaseAndMalformedModelFailuresKeepTheirHttpContracts() throws Exception {
        String token = bearer(UserRole.USER);
        when(search.search(eq(QUESTION), any(FaqRequestBudget.class))).thenThrow(
                new org.springframework.dao.DataAccessResourceFailureException("test database unavailable"));
        mvc.perform(post(PATH).header(HttpHeaders.AUTHORIZATION, token)
                        .contentType(MediaType.APPLICATION_JSON).content(VALID_BODY))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("DATABASE_BUSY"))
                .andExpect(jsonPath("$.data").doesNotExist());
        verifyNoInteractions(selector, answerService);

        FaqSearchResult selected = mock(FaqSearchResult.class);
        var candidates = List.of(selected);
        doReturn(candidates).when(search).search(eq(QUESTION), any(FaqRequestBudget.class));
        when(selector.select(eq(QUESTION), eq(candidates), any(FaqRequestBudget.class))).thenReturn(Optional.of(selected));
        when(answerService.generateAnswer(eq(QUESTION), eq(selected), any(FaqRequestBudget.class))).thenThrow(
                new IllegalStateException("FAQ answer response did not contain a valid answer"));
        mvc.perform(post(PATH).header(HttpHeaders.AUTHORIZATION, token)
                        .contentType(MediaType.APPLICATION_JSON).content(VALID_BODY))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("FAQ_UNAVAILABLE"))
                .andExpect(jsonPath("$.data").doesNotExist());
    }

    @Test
    void dailyLimitReturnsRetryAfterWithoutCallingProvider() throws Exception {
        doThrow(new FaqLimitException(ErrorCode.FAQ_USER_DAILY_LIMIT_EXCEEDED, 42))
                .when(quota).reserve(42L);
        mvc.perform(post(PATH).header(HttpHeaders.AUTHORIZATION, bearer(UserRole.USER))
                        .header(HttpHeaders.ORIGIN, "https://test.irummate.com")
                        .contentType(MediaType.APPLICATION_JSON).content(VALID_BODY))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().string(HttpHeaders.RETRY_AFTER, "42"))
                .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_EXPOSE_HEADERS, HttpHeaders.RETRY_AFTER))
                .andExpect(jsonPath("$.code").value("FAQ_USER_DAILY_LIMIT_EXCEEDED"));
        verifyNoInteractions(chat, search, selector, answerService);
    }

    @Test
    void emptyFaqReturnsUnavailableWithoutChargingQuota() throws Exception {
        when(repository.existsByIsActiveTrueAndEmbeddingIsNotNull()).thenReturn(false);
        mvc.perform(post(PATH).header(HttpHeaders.AUTHORIZATION, bearer(UserRole.USER))
                        .contentType(MediaType.APPLICATION_JSON).content(VALID_BODY))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("FAQ_UNAVAILABLE"));
        verifyNoInteractions(quota, chat, search, selector, answerService);
    }
}
