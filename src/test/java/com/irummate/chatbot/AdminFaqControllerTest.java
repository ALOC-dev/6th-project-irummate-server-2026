package com.irummate.chatbot;

import com.irummate.domain.auth.entity.OnboardingStage;
import com.irummate.domain.chatbot.init.DormitoryFaqSeeder;

import com.irummate.domain.admin.controller.AdminFaqController;
import com.irummate.domain.chatbot.dto.AdminFaqDtos.AddResponse;
import com.irummate.domain.chatbot.dto.AdminFaqDtos.Item;
import com.irummate.domain.chatbot.dto.AdminFaqDtos.ListResponse;
import com.irummate.domain.chatbot.dto.AdminFaqDtos.NewFaq;
import com.irummate.domain.chatbot.entity.FaqCategory;
import com.irummate.domain.chatbot.service.AdminFaqService;
import com.irummate.domain.user.entity.UserRole;
import com.irummate.domain.user.entity.UserStatus;
import com.irummate.domain.user.entity.Users;
import com.irummate.domain.user.repository.UsersRepository;
import com.irummate.global.config.SecurityConfig;
import com.irummate.global.jwt.JwtAuthenticationFilter;
import com.irummate.global.jwt.JwtProperties;
import com.irummate.global.jwt.JwtTokenProvider;
import com.irummate.global.security.SecurityErrorResponseWriter;
import com.irummate.global.util.HashIdsUtils;
import com.irummate.global.security.AccessTokenAuthenticationService;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;
import java.util.Optional;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(controllers = AdminFaqController.class, properties = {
        "spring.config.import=",
        "jwt.secret=admin-faq-test-signing-key-at-least-32-bytes",
        "jwt.access-token-expiration=3600000",
        "hashids.salt=admin-faq-test-salt",
        "hashids.minlength=8"
})
@EnableConfigurationProperties(JwtProperties.class)
@Import({SecurityConfig.class, SecurityErrorResponseWriter.class, JwtAuthenticationFilter.class,
        JwtTokenProvider.class, HashIdsUtils.class})
class AdminFaqControllerTest {
    private static final String PATH = "/api/admin/chatbot/faqs";
    private static final String ADD_BODY = """
            {"faqs":[{"sourceKey":"dorm-faq-01","category":"FACILITY","question":"Q","answer":"A"}]}
            """;

    @Autowired private MockMvc mvc;
    @Autowired private JwtTokenProvider tokens;
    @Autowired private HashIdsUtils hashIds;
    @MockitoBean private UsersRepository users;
    @MockitoBean private AccessTokenAuthenticationService accessTokens;
    @MockitoBean private AdminFaqService service;
    @MockitoBean private DormitoryFaqSeeder seeder;

    @Test
    void restrictsAllOperationsToAdmins() throws Exception {
        String userToken = bearer(UserRole.USER);
        mvc.perform(get(PATH)).andExpect(status().isUnauthorized());
        mvc.perform(get(PATH).header(HttpHeaders.AUTHORIZATION, userToken)).andExpect(status().isForbidden());
        mvc.perform(post(PATH).header(HttpHeaders.AUTHORIZATION, userToken)
                        .contentType(MediaType.APPLICATION_JSON).content(ADD_BODY))
                .andExpect(status().isForbidden());
        mvc.perform(patch(PATH + "/3/active").header(HttpHeaders.AUTHORIZATION, userToken)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"active\":false}"))
                .andExpect(status().isForbidden());
        mvc.perform(post(PATH + "/seed").header(HttpHeaders.AUTHORIZATION, userToken))
                .andExpect(status().isForbidden());
        verifyNoInteractions(service, seeder);
    }

    @Test
    void adminCanExplicitlySeedFaqs() throws Exception {
        when(seeder.seedIfEmpty()).thenReturn(44);
        mvc.perform(post(PATH + "/seed").header(HttpHeaders.AUTHORIZATION, bearer(UserRole.ADMIN)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.added").value(44));
    }

    @Test
    void exposesListAddAndDeactivateOperations() throws Exception {
        String adminToken = bearer(UserRole.ADMIN);
        var newFaq = new NewFaq("dorm-faq-01", FaqCategory.FACILITY, "Q", "A");
        var item = new Item(3, newFaq.sourceKey(), newFaq.category(), newFaq.question(), newFaq.answer(), true);
        when(service.list()).thenReturn(new ListResponse(List.of(item)));
        when(service.add(List.of(newFaq))).thenReturn(new AddResponse(1, 0));

        mvc.perform(get(PATH).header(HttpHeaders.AUTHORIZATION, adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.faqs[0].active").value(true))
                .andExpect(jsonPath("$.data.faqs[0].embedding").doesNotExist());
        mvc.perform(post(PATH).header(HttpHeaders.AUTHORIZATION, adminToken)
                        .contentType(MediaType.APPLICATION_JSON).content(ADD_BODY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.added").value(1))
                .andExpect(jsonPath("$.data.skipped").value(0));
        mvc.perform(patch(PATH + "/3/active").header(HttpHeaders.AUTHORIZATION, adminToken)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"active\":false}"))
                .andExpect(status().isNoContent());
        verify(service).changeActive(3, false);
    }

    @Test
    void rejectsInvalidBatchItemsAndMissingActiveFlag() throws Exception {
        String adminToken = bearer(UserRole.ADMIN);
        for (String body : List.of("{\"faqs\":[]}", "{\"faqs\":[null]}", ADD_BODY.replace("dorm-faq-01", "invalid key"))) {
            mvc.perform(post(PATH).header(HttpHeaders.AUTHORIZATION, adminToken)
                            .contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isBadRequest());
        }
        mvc.perform(patch(PATH + "/3/active").header(HttpHeaders.AUTHORIZATION, adminToken)
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(service);
    }

    private String bearer(UserRole role) {
        long userId = 42L;
        Users user = mock(Users.class);
        when(user.getRole()).thenReturn(role);
        when(user.getStatus()).thenReturn(UserStatus.ACTIVE);
        when(users.findById(userId)).thenReturn(Optional.of(user));
        String token = tokens.createAccessToken(hashIds.encode(userId), role.name(), "admin-faq-test-session");
        when(accessTokens.authenticate(token)).thenReturn(new AccessTokenAuthenticationService.AuthenticatedAccessToken(userId, role, UUID.randomUUID(), Instant.now().plusSeconds(60), OnboardingStage.COMPLETE));
        return "Bearer " + token;
    }
}
