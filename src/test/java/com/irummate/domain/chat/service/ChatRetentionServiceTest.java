package com.irummate.domain.chat.service;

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
import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(classes = ChatRetentionServiceTest.Config.class, properties = {
        "spring.config.import=",
        "spring.jpa.hibernate.ddl-auto=none",
        "spring.sql.init.mode=never",
        "spring.main.web-application-type=none",
        "chat.retention.enabled=false"
})
class ChatRetentionServiceTest {
    private static final LocalDateTime NOW = LocalDateTime.of(2027, 5, 1, 3, 35, 45);

    @Autowired private ChatRetentionService retention;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private DataSource dataSource;

    @BeforeEach
    void createTables() {
        jdbc.execute("""
                CREATE TABLE IF NOT EXISTS chat_rooms (
                    id BIGINT PRIMARY KEY, type TEXT NOT NULL, status TEXT NOT NULL
                )
                """);
        jdbc.execute("""
                CREATE TABLE IF NOT EXISTS chat_messages (
                    id BIGINT PRIMARY KEY, room_id BIGINT NOT NULL REFERENCES chat_rooms(id),
                    created_at TIMESTAMP NOT NULL
                )
                """);
        jdbc.execute("""
                CREATE TABLE IF NOT EXISTS chat_room_members (
                    room_id BIGINT REFERENCES chat_rooms(id), user_id BIGINT,
                    PRIMARY KEY (room_id, user_id)
                )
                """);
        jdbc.execute("""
                CREATE TABLE IF NOT EXISTS user_reports (
                    reporter_id BIGINT, reported_id BIGINT, source_type TEXT, status TEXT
                )
                """);
        new ResourceDatabasePopulator(new FileSystemResource("migration-chat-retention.sql")).execute(dataSource);
        jdbc.execute("TRUNCATE user_reports, chat_room_members, chat_messages, chat_rooms");
    }

    @Test
    void respectsBothCutoffsAndKeepsPendingReportAndLegacyRooms() {
        room(1, "MATCH", "OPEN", null);
        room(2, "MATCH", "CLOSED", NOW.minusDays(30));
        room(3, "RECRUITMENT", "CLOSED", NOW.minusDays(30));
        room(4, "RECRUITMENT", "CLOSED", NOW.minusDays(30).plusSeconds(1));
        room(5, "RECRUITMENT", "CLOSED", null);
        room(6, "MATCH", "CLOSED", NOW.minusDays(60));
        room(7, "RECRUITMENT", "OPEN", null);

        message(101, 1, NOW.minusDays(90));
        message(102, 1, NOW.minusDays(90).plusSeconds(1));
        message(201, 2, NOW.minusDays(31));
        message(301, 3, NOW.minusDays(31));
        message(401, 4, NOW.minusDays(120));
        message(501, 5, NOW.minusDays(120));
        message(601, 6, NOW.minusDays(120));
        message(701, 7, NOW.minusDays(120));
        jdbc.update("INSERT INTO chat_room_members VALUES (3, 30), (6, 10), (6, 20)");
        jdbc.update("INSERT INTO user_reports VALUES (10, 20, 'CHAT', 'PENDING')");

        assertThat(retention.purgeBatch(NOW)).isEqualTo(new ChatRetentionService.PurgeResult(1, 3, 2));
        assertThat(jdbc.queryForList("SELECT id FROM chat_rooms ORDER BY id", Long.class))
                .containsExactly(1L, 4L, 5L, 6L, 7L);
        assertThat(jdbc.queryForList("SELECT id FROM chat_messages ORDER BY id", Long.class))
                .containsExactly(102L, 401L, 501L, 601L, 701L);
        assertThat(jdbc.queryForObject("SELECT closed_at FROM chat_rooms WHERE id = 5", LocalDateTime.class))
                .isEqualTo(NOW);
        assertThat(jdbc.queryForList("SELECT room_id FROM chat_room_members ORDER BY user_id", Long.class))
                .containsExactly(6L, 6L);

        jdbc.update("UPDATE user_reports SET status = 'REVIEWED'");
        assertThat(retention.purgeBatch(NOW)).isEqualTo(new ChatRetentionService.PurgeResult(0, 1, 1));
    }

    @Test
    void deletesAtMostFiveHundredMessagesAndKeepsNonemptyRoomUntilNextBatch() {
        room(1, "RECRUITMENT", "CLOSED", NOW.minusDays(31));
        jdbc.update("""
                INSERT INTO chat_messages(id, room_id, created_at)
                SELECT id, 1, ? FROM generate_series(1, 501) AS id
                """, NOW.minusDays(32));
        jdbc.update("INSERT INTO chat_room_members VALUES (1, 10)");

        assertThat(retention.purgeBatch(NOW)).isEqualTo(new ChatRetentionService.PurgeResult(0, 500, 0));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM chat_room_members", Integer.class)).isEqualTo(1);
        assertThat(retention.purgeBatch(NOW)).isEqualTo(new ChatRetentionService.PurgeResult(0, 1, 1));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM chat_room_members", Integer.class)).isZero();
    }

    private void room(long id, String type, String status, LocalDateTime closedAt) {
        jdbc.update("INSERT INTO chat_rooms (id, type, status, closed_at) VALUES (?, ?, ?, ?)",
                id, type, status, closedAt);
    }

    private void message(long id, long roomId, LocalDateTime createdAt) {
        jdbc.update("INSERT INTO chat_messages VALUES (?, ?, ?)", id, roomId, createdAt);
    }

    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    @Import(ChatRetentionService.class)
    static class Config {
        @Bean
        @ServiceConnection
        PostgreSQLContainer postgres() {
            return new PostgreSQLContainer(
                    DockerImageName.parse("pgvector/pgvector:pg17").asCompatibleSubstituteFor("postgres"));
        }
    }
}
