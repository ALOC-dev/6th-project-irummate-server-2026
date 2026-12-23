package com.irummate.global;

import com.irummate.domain.user.repository.UsersRepository;
import com.irummate.global.config.SecurityConfig;
import com.irummate.global.jwt.JwtAuthenticationFilter;
import com.irummate.global.jwt.JwtTokenProvider;
import com.irummate.global.security.SecurityErrorResponseWriter;
import com.irummate.global.util.HashIdsUtils;
import com.irummate.global.security.AccessTokenAuthenticationService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.SQLException;

import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(classes = HealthProbeTest.TestConfig.class, properties = {
        "spring.config.import=", "spring.sql.init.mode=never"
})
@AutoConfigureMockMvc
class HealthProbeTest {

    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration(exclude = {
            org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration.class,
            org.springframework.boot.data.jpa.autoconfigure.DataJpaRepositoriesAutoConfiguration.class
    })
    @Import({SecurityConfig.class, JwtAuthenticationFilter.class, SecurityErrorResponseWriter.class})
    static class TestConfig {}

    @Autowired MockMvc mvc;
    @MockitoBean DataSource dataSource;
    @MockitoBean UsersRepository users;
    @MockitoBean JwtTokenProvider tokens;
    @MockitoBean HashIdsUtils hashIds;
    @MockitoBean AccessTokenAuthenticationService accessTokens;

    @Test
    void readinessChecksDatabaseWithoutExposingDetails() throws Exception {
        Connection connection = mock(Connection.class);
        DatabaseMetaData metadata = mock(DatabaseMetaData.class);
        when(dataSource.getConnection()).thenReturn(connection);
        when(connection.getMetaData()).thenReturn(metadata);
        when(metadata.getDatabaseProductName()).thenReturn("PostgreSQL");
        when(connection.isValid(anyInt())).thenReturn(true);

        mvc.perform(get("/actuator/health/readiness"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"))
                .andExpect(jsonPath("$.components").doesNotExist())
                .andExpect(jsonPath("$.details").doesNotExist());
        verify(connection).isValid(anyInt());
    }

    @Test
    void databaseOutageAffectsOnlyReadiness() throws Exception {
        when(dataSource.getConnection()).thenThrow(new SQLException("simulated database outage"));
        mvc.perform(get("/actuator/health/liveness"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"));
        verify(dataSource, never()).getConnection();

        mvc.perform(get("/actuator/health/readiness"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.status").value("DOWN"))
                .andExpect(jsonPath("$.components").doesNotExist())
                .andExpect(jsonPath("$.details").doesNotExist());
    }

    @Test
    void otherManagementPathsAreNotPublic() throws Exception {
        for (String path : new String[]{"/actuator", "/actuator/health", "/actuator/health/db", "/actuator/env"}) {
            mvc.perform(get(path)).andExpect(status().isUnauthorized());
        }
    }
}
