package com.irummate.domain.privacy.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.core.io.FileSystemResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

import javax.sql.DataSource;
import java.time.Instant;
import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(classes = PrivacyRecordRetentionServiceTest.Config.class, properties = {
        "spring.config.import=",
        "spring.jpa.hibernate.ddl-auto=none",
        "spring.sql.init.mode=never",
        "spring.main.web-application-type=none"
})
class PrivacyRecordRetentionServiceTest {
    @Autowired private PrivacyRecordRetentionService retention;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private DataSource dataSource;

    @BeforeEach
    void createTables() {
        jdbc.execute("""
                CREATE TABLE IF NOT EXISTS recruitments (
                    id BIGINT PRIMARY KEY, status TEXT, canceled_at TIMESTAMP,
                    completed_at TIMESTAMP, cancel_reason TEXT
                );
                CREATE TABLE IF NOT EXISTS recruitment_participants (
                    id BIGINT PRIMARY KEY, recruitment_id BIGINT REFERENCES recruitments(id),
                    status TEXT, left_at TIMESTAMP, removal_reason TEXT
                );
                CREATE TABLE IF NOT EXISTS user_reports (
                    id BIGINT PRIMARY KEY, status TEXT, reviewed_at TIMESTAMP
                );
                CREATE TABLE IF NOT EXISTS user_bans (id BIGINT PRIMARY KEY, lifted_at TIMESTAMP);
                CREATE TABLE IF NOT EXISTS users (id BIGINT PRIMARY KEY, status TEXT, withdrawn_at TIMESTAMP);
                CREATE TABLE IF NOT EXISTS apple_credentials (
                    user_id BIGINT PRIMARY KEY REFERENCES users(id), revocation_pending BOOLEAN
                );
                CREATE TABLE IF NOT EXISTS pending_signups (
                    id BIGINT PRIMARY KEY, provider TEXT, token_hash TEXT, expires_at TIMESTAMPTZ,
                    revocation_retry_at TIMESTAMPTZ
                );
                TRUNCATE recruitment_participants, recruitments, user_reports, user_bans,
                    apple_credentials, pending_signups, users;
                """);
        new ResourceDatabasePopulator(new FileSystemResource("migration-privacy-retention.sql")).execute(dataSource);
    }

    @Test
    void purgesOnlyExpiredParticipationReasonsReportsBansAndWithdrawalTime() {
        jdbc.execute("""
                INSERT INTO recruitments VALUES
                    (1, 'ENDED', NULL, '2027-04-01 03:50:25', NULL),
                    (2, 'CANCELLED', '2027-04-01 03:50:25', NULL, 'cancel reason'),
                    (3, 'OPEN', NULL, NULL, NULL),
                    (4, 'CANCELLED', '2027-04-01 03:50:26', NULL, 'recent reason');
                INSERT INTO recruitment_participants VALUES
                    (11, 1, 'JOINED', NULL, NULL), (21, 2, 'JOINED', NULL, NULL),
                    (31, 3, 'REMOVED', '2027-04-01 03:50:25', 'removal reason'),
                    (32, 3, 'REMOVED', '2027-04-01 03:50:26', 'recent reason'),
                    (41, 4, 'JOINED', NULL, NULL);
                INSERT INTO user_reports VALUES
                    (1, 'REVIEWED', '2027-04-01 03:50:25'),
                    (2, 'PENDING', NULL), (3, 'ACTION_TAKEN', '2027-04-01 03:50:26');
                INSERT INTO user_bans VALUES (1, '2027-01-31 03:50:25'), (2, NULL), (3, '2027-01-31 03:50:26');
                INSERT INTO users VALUES
                    (1, 'WITHDRAWN', '2027-04-01 03:50:25'),
                    (2, 'WITHDRAWN', '2027-04-01 03:50:26');
                """);

        assertThat(retention.purgeBatch(LocalDateTime.of(2027, 5, 1, 3, 50, 25))).isEqualTo(7);
        assertThat(ids("SELECT id FROM recruitment_participants ORDER BY id")).containsExactly(31L, 32L, 41L);
        assertThat(ids("SELECT id FROM recruitment_participants WHERE removal_reason IS NOT NULL")).containsExactly(32L);
        assertThat(ids("SELECT id FROM recruitments WHERE cancel_reason IS NOT NULL")).containsExactly(4L);
        assertThat(ids("SELECT id FROM user_reports ORDER BY id")).containsExactly(2L, 3L);
        assertThat(ids("SELECT id FROM user_bans ORDER BY id")).containsExactly(2L, 3L);
        assertThat(ids("SELECT id FROM users WHERE status = 'WITHDRAWN' ORDER BY id")).containsExactly(1L, 2L);
        assertThat(ids("SELECT id FROM users WHERE withdrawn_at IS NOT NULL")).containsExactly(2L);
    }

    @Test
    void purgesAppleFailuresSevenDaysAfterFirstFailureInBothFlows() {
        jdbc.execute("""
                INSERT INTO users VALUES (1, 'WITHDRAWN', NULL), (2, 'WITHDRAWN', NULL), (3, 'ACTIVE', NULL);
                INSERT INTO apple_credentials (user_id, revocation_pending, revocation_failed_at) VALUES
                    (1, TRUE, '2027-04-24 00:00:00Z'), (2, TRUE, '2027-04-24 00:00:01Z'),
                    (3, FALSE, NULL);
                INSERT INTO pending_signups (id, provider, token_hash, revocation_failed_at) VALUES
                    (1, 'APPLE', NULL, '2027-04-24 00:00:00Z'),
                    (2, 'APPLE', NULL, '2027-04-24 00:00:01Z'),
                    (3, 'APPLE', 'fresh-signup', NULL);
                """);

        assertThat(retention.purgeExpiredAppleFailures(Instant.parse("2027-05-01T00:00:00Z"))).isEqualTo(2);
        assertThat(ids("SELECT user_id FROM apple_credentials ORDER BY user_id")).containsExactly(2L, 3L);
        assertThat(ids("SELECT id FROM pending_signups ORDER BY id")).containsExactly(2L, 3L);
    }

    private java.util.List<Long> ids(String query) {
        return jdbc.queryForList(query, Long.class);
    }

    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    @Import(PrivacyRecordRetentionService.class)
    static class Config {
        @Bean
        @ServiceConnection
        PostgreSQLContainer postgres() {
            return new PostgreSQLContainer(DockerImageName.parse("pgvector/pgvector:pg17")
                    .asCompatibleSubstituteFor("postgres"));
        }
    }
}
