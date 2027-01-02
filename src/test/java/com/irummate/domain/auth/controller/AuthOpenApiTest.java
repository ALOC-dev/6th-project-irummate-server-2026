package com.irummate.domain.auth.controller;

import com.irummate.domain.auth.service.AppleNonceService;
import com.irummate.domain.auth.service.AuthService;
import com.irummate.domain.auth.service.SignupService;
import com.irummate.domain.auth.service.ReviewLoginCredentials;
import com.irummate.global.config.OriginProperties;
import com.irummate.global.jwt.JwtAuthenticationFilter;
import com.irummate.global.jwt.JwtProperties;
import org.junit.jupiter.api.Test;
import org.springdoc.core.configuration.SpringDocConfiguration;
import org.springdoc.core.properties.SpringDocConfigProperties;
import org.springdoc.webmvc.core.configuration.SpringDocWebMvcConfiguration;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(controllers = AuthController.class, properties = {
        "spring.config.import=",
        "jwt.secret=auth-openapi-test-signing-key-at-least-32-bytes",
        "jwt.access-token-expiration=3600000",
        "hashids.salt=auth-openapi-test-salt",
        "hashids.minlength=8"
})
@AutoConfigureMockMvc(addFilters = false)
@EnableConfigurationProperties({JwtProperties.class, OriginProperties.class})
@ImportAutoConfiguration({SpringDocConfiguration.class, SpringDocConfigProperties.class, SpringDocWebMvcConfiguration.class})
class AuthOpenApiTest {
    @Autowired private MockMvc mvc;
    @MockitoBean private AuthService auth;
    @MockitoBean private ReviewLoginCredentials reviewCredentials;
    @MockitoBean private SignupService signups;
    @MockitoBean private AppleNonceService appleNonces;
    @MockitoBean private JwtAuthenticationFilter jwtFilter;

    @Test
    void statusAndLoginExposeDistinctUserSchemas() throws Exception {
        mvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.components.schemas.AuthStatusResponseDto.properties.user['$ref']")
                        .value("#/components/schemas/AuthStatusUserInfo"))
                .andExpect(jsonPath("$.components.schemas.LoginResponseDto.properties.user['$ref']")
                        .value("#/components/schemas/UserInfo"))
                .andExpect(jsonPath("$.components.schemas.AuthStatusUserInfo.properties.certificationStatus").exists())
                .andExpect(jsonPath("$.components.schemas.AuthStatusUserInfo.properties.detailsCompleted").exists())
                .andExpect(jsonPath("$.components.schemas.AuthStatusUserInfo.properties.surveyCompleted").exists());
    }
}
