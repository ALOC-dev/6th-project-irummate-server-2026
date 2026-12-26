package com.irummate.domain.user.init;

import lombok.RequiredArgsConstructor;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "app.schema.initialize-nickname-index", havingValue = "true", matchIfMissing = true)
@RequiredArgsConstructor
public class UserSchemaInitializer implements ApplicationRunner {
    private final JdbcTemplate jdbcTemplate;

    @Override
    public void run(ApplicationArguments args) {
        jdbcTemplate.execute("CREATE UNIQUE INDEX IF NOT EXISTS uk_users_nickname_live " +
                "ON users (lower(btrim(nickname))) WHERE status <> 'WITHDRAWN'");
    }
}
