package com.irummate.domain.calendar.controller;

import com.irummate.domain.calendar.service.CalendarEventService;
import com.irummate.domain.calendar.service.CalendarExtractionResultService;
import com.irummate.global.config.SecurityConfig;
import com.irummate.global.jwt.JwtAuthenticationFilter;
import com.irummate.global.jwt.JwtProperties;
import com.irummate.global.jwt.JwtTokenProvider;
import com.irummate.global.security.AccessTokenAuthenticationService;
import com.irummate.global.security.SecurityErrorResponseWriter;
import com.irummate.global.util.HashIdsUtils;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.springdoc.core.configuration.SpringDocConfiguration;
import org.springdoc.core.properties.SpringDocConfigProperties;
import org.springdoc.webmvc.core.configuration.SpringDocWebMvcConfiguration;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(controllers = AdminCalendarController.class, properties = {
        "spring.config.import=",
        "jwt.secret=calendar-openapi-test-signing-key-at-least-32-bytes",
        "jwt.access-token-expiration=3600000",
        "hashids.salt=calendar-openapi-test-salt",
        "hashids.minlength=8"
})
@EnableConfigurationProperties(JwtProperties.class)
@Import({SecurityConfig.class, SecurityErrorResponseWriter.class, JwtAuthenticationFilter.class,
        JwtTokenProvider.class, HashIdsUtils.class})
@ImportAutoConfiguration({SpringDocConfiguration.class, SpringDocConfigProperties.class, SpringDocWebMvcConfiguration.class})
@ExtendWith(OutputCaptureExtension.class)
class AdminCalendarOpenApiTest {

    @Autowired private MockMvc mvc;
    @MockitoBean private AccessTokenAuthenticationService accessTokens;
    @MockitoBean private CalendarEventService calendar;
    @MockitoBean private CalendarExtractionResultService extractions;

    @Test
    void documentsPatchFieldsWithoutIntrospectingObjectNode(CapturedOutput output) throws Exception {
        var response = mvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.paths['/api/admin/dormitory-schedules/{eventId}'].patch.requestBody.content['application/json'].schema['$ref']")
                        .value("#/components/schemas/CalendarEventPatch"))
                .andExpect(jsonPath("$.components.schemas.CalendarEventPatch.properties.title").exists())
                .andExpect(jsonPath("$.components.schemas.CalendarEventPatch.properties.category").exists())
                .andExpect(jsonPath("$.components.schemas.CalendarEventPatch.properties.audience").exists())
                .andExpect(jsonPath("$.components.schemas.CalendarEventPatch.properties.description").exists())
                .andExpect(jsonPath("$.components.schemas.CalendarEventPatch.properties.allDay").exists())
                .andExpect(jsonPath("$.components.schemas.CalendarEventPatch.properties.startAt").exists())
                .andExpect(jsonPath("$.components.schemas.CalendarEventPatch.properties.endAt").exists())
                .andExpect(jsonPath("$.components.schemas.CalendarEventPatch.properties.noticeId").exists())
                .andExpect(jsonPath("$.components.schemas.CalendarEventPatch.required").doesNotExist())
                .andExpect(jsonPath("$.components.schemas.CalendarEventPatch.additionalProperties").value(false))
                .andExpect(jsonPath("$.components.schemas.CalendarEventPatch.minProperties").value(1))
                .andExpect(jsonPath("$.components.schemas.CalendarEventPatch.properties.endAt.format").value("date-time"))
                .andReturn().getResponse();
        var properties = JsonMapper.builder().build().readTree(response.getContentAsString())
                .path("components").path("schemas").path("CalendarEventPatch").path("properties");
        for (String field : List.of("audience", "description", "endAt", "noticeId")) {
            var schema = properties.path(field);
            assertThat(schema.path("nullable").asBoolean(false)
                    || schema.path("type").valueStream().anyMatch(type -> "null".equals(type.asString())))
                    .as("%s must allow null: %s", field, schema).isTrue();
        }
        assertThat(output.getAll()).doesNotContain("Conflicting setter definitions for property");
    }

    @Test
    void preservesExplicitNullAndOmittedFieldsForRuntimePatch() throws Exception {
        mvc.perform(patch("/api/admin/dormitory-schedules/7").with(user("admin").roles("ADMIN"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"title":"수정 일정","description":null}
                                """))
                .andExpect(status().isOk());

        var patch = ArgumentCaptor.forClass(ObjectNode.class);
        verify(calendar).update(eq(7L), patch.capture());
        assertThat(patch.getValue().get("title").asString()).isEqualTo("수정 일정");
        assertThat(patch.getValue().has("description")).isTrue();
        assertThat(patch.getValue().get("description").isNull()).isTrue();
        assertThat(patch.getValue().has("startAt")).isFalse();
    }
}
