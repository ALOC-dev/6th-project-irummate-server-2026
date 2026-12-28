package com.irummate.domain.recruitment.service;

import com.irummate.domain.chat.repository.ChatRoomRepository;
import com.irummate.domain.chat.scheduler.RecruitmentChatRoomExpiryScheduler;
import com.irummate.domain.chat.service.RecruitmentChatRoomExpiryService;
import com.irummate.domain.recruitment.repository.RecruitmentsRepository;
import com.irummate.domain.recruitment.scheduler.RecruitmentScheduler;
import com.irummate.domain.recruitment.dto.RecruitmentParticipationView;
import com.irummate.domain.recruitment.entity.RecruitmentCategory;
import com.irummate.domain.recruitment.entity.RecruitmentParticipantStatus;
import com.irummate.domain.recruitment.entity.RecruitmentVisibility;
import com.irummate.domain.recruitment.entity.Recruitments;
import com.irummate.global.config.JpaAuditingConfig;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.data.domain.PageRequest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.doThrow;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;

@SpringBootTest(
        classes = RecruitmentLifecycleBatchTest.PersistenceConfiguration.class,
        webEnvironment = SpringBootTest.WebEnvironment.NONE,
        properties = {
                "spring.config.import=",
                "spring.jpa.hibernate.ddl-auto=create-drop",
                "spring.sql.init.mode=never"
        }
)
class RecruitmentLifecycleBatchTest {

    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    @EntityScan("com.irummate.domain")
    @EnableJpaRepositories(basePackageClasses = {RecruitmentsRepository.class, ChatRoomRepository.class})
    // 생성/수정 시각 자동 기록(JpaAuditingConfig)과 서비스가 쓰는 Clock 등록
    @Import({RecruitmentLifecycleService.class, RecruitmentChatRoomExpiryService.class,
            RecruitmentChatRoomExpiryScheduler.class, JpaAuditingConfig.class})
    static class PersistenceConfiguration {
        @Bean
        Clock clock() {
            ZoneId zone = ZoneId.of("Asia/Seoul");
            return Clock.fixed(NOW.atZone(zone).toInstant(), zone);
        }

        @Bean
        @ServiceConnection
        PostgreSQLContainer postgres() {
            return new PostgreSQLContainer(
                    DockerImageName.parse("pgvector/pgvector:pg17").asCompatibleSubstituteFor("postgres"))
                    .withInitScript("db/test-init.sql");
        }
    }

    private static final LocalDateTime NOW = LocalDateTime.now(ZoneId.of("Asia/Seoul")).withNano(0);
    private static final LocalDateTime OLD = NOW.minusDays(2);

    @Autowired
    private RecruitmentsRepository repository;
    @Autowired
    private RecruitmentLifecycleService lifecycleService;
    @MockitoBean
    private RecruitmentNotificationService recruitmentNotifications;
    @Autowired
    private RecruitmentChatRoomExpiryService expiryService;
    @Autowired
    private RecruitmentChatRoomExpiryScheduler expiryScheduler;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private DataSource dataSource;
    @Autowired
    private PlatformTransactionManager transactionManager;

    private Long authorId;

    @BeforeEach
    void setUp() {
        jdbc.update("DELETE FROM chat_rooms");
        jdbc.update("DELETE FROM match_requests");
        jdbc.update("DELETE FROM recruitment_participants");
        jdbc.update("DELETE FROM recruitments");
        jdbc.update("DELETE FROM users");
        authorId = jdbc.queryForObject("""
                INSERT INTO users (provider, oauth_id, nickname, role, status, created_at, updated_at)
                VALUES ('KAKAO', 'batch-test', 'batch-test', 'USER', 'ACTIVE', ?, ?)
                RETURNING id
                """, Long.class, OLD, OLD);
    }

    @Test
    void schedulerPersistsClosedAtDeadlineAndLeavesFutureAndMatchRoomsOpen() {
        long expired = insertRecruitmentRoom("OPEN", NOW);
        long future = insertRecruitmentRoom("OPEN", NOW.plusSeconds(1));
        long cancelled = insertRecruitmentRoom("CLOSED", NOW.plusHours(1));
        long otherUser = jdbc.queryForObject("""
                INSERT INTO users (provider, oauth_id, nickname, role, status, created_at, updated_at)
                VALUES ('KAKAO', 'batch-match', 'batch-match', 'USER', 'ACTIVE', ?, ?) RETURNING id
                """, Long.class, OLD, OLD);
        long match = jdbc.queryForObject("""
                WITH matching AS (
                    INSERT INTO match_requests (user_low_id, user_high_id, user_low_status, user_high_status,
                                                match_percentage, created_at)
                    VALUES (?, ?, 'HEART', 'HEART', 90, ?) RETURNING match_request_id
                )
                INSERT INTO chat_rooms (type, status, match_request_id, created_at)
                SELECT 'MATCH', 'OPEN', match_request_id, ? FROM matching RETURNING id
                """, Long.class, authorId, otherUser, OLD, OLD);

        expiryScheduler.closeExpiredRooms();

        assertEquals("CLOSED", roomStatus(expired));
        assertEquals("OPEN", roomStatus(future));
        assertEquals("CLOSED", roomStatus(cancelled));
        assertEquals("OPEN", roomStatus(match));
        assertEquals(0, expiryService.closeExpiredRooms());
    }

    @Test
    void skipsLockedRoomAndDrainsOverdueRoomsAcrossBatches() throws Exception {
        long locked = insertRecruitmentRoom("OPEN", NOW.minusHours(2));
        for (int i = 0; i < 50; i++) {
            insertRecruitmentRoom("OPEN", NOW.minusHours(1));
        }
        long last = insertRecruitmentRoom("OPEN", NOW.minusHours(1));

        try (var connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            try (var statement = connection.prepareStatement("SELECT id FROM chat_rooms WHERE id = ? FOR UPDATE")) {
                statement.setLong(1, locked);
                try (var result = statement.executeQuery()) {
                    assertTrue(result.next());
                }
            }
            assertEquals(50, expiryService.closeExpiredRooms());
            assertEquals("OPEN", roomStatus(locked));
            assertEquals("OPEN", roomStatus(last));
            connection.rollback();
        }

        assertEquals(2, expiryService.closeExpiredRooms());
        assertEquals("CLOSED", roomStatus(locked));
        assertEquals("CLOSED", roomStatus(last));
        assertEquals(0, expiryService.closeExpiredRooms());
    }

    private long insertRecruitmentRoom(String status, LocalDateTime closeAt) {
        LocalDateTime activityAt = closeAt.minusHours(72);
        long recruitment = insert("ENDED", activityAt, activityAt.minusHours(1), null, null);
        return jdbc.queryForObject("""
                INSERT INTO chat_rooms (type, status, recruitment_id, close_at, created_at)
                VALUES ('RECRUITMENT', ?, ?, ?, ?) RETURNING id
                """, Long.class, status, recruitment, closeAt, OLD);
    }

    private String roomStatus(long id) {
        return jdbc.queryForObject("SELECT status FROM chat_rooms WHERE id = ?", String.class, id);
    }

    @Test
    void endingPreservesExistingClosureAndExcludesInactiveOrFuturePosts() {
        Long open = insert("OPEN", NOW, NOW.minusHours(1), null, null);
        Long closed = insert("CLOSED", NOW.minusMinutes(1), NOW.minusHours(1), "FULL", OLD);
        Long cancelled = insert("CANCELLED", NOW, NOW.minusHours(1), null, null);
        Long ended = insert("ENDED", NOW, NOW.minusHours(1), null, null);
        Long future = insert("OPEN", NOW.plusHours(1), NOW.plusMinutes(30), null, null);

        assertEquals(2, runBatch(true, 50));

        Map<String, Object> openRow = row(open);
        assertEquals("ENDED", openRow.get("status"));
        assertEquals(Timestamp.valueOf(NOW), openRow.get("closed_at"));
        assertEquals(Timestamp.valueOf(NOW), openRow.get("completed_at"));
        assertEquals(Timestamp.valueOf(NOW), openRow.get("updated_at"));
        assertNull(openRow.get("close_reason"));
        assertEquals(1, openRow.get("now_participants"));

        Map<String, Object> closedRow = row(closed);
        assertEquals("ENDED", closedRow.get("status"));
        assertEquals("FULL", closedRow.get("close_reason"));
        assertEquals(Timestamp.valueOf(OLD), closedRow.get("closed_at"));
        assertEquals(Timestamp.valueOf(NOW), closedRow.get("completed_at"));
        assertEquals(Timestamp.valueOf(NOW), closedRow.get("updated_at"));

        assertEquals("CANCELLED", row(cancelled).get("status"));
        assertEquals(Timestamp.valueOf(OLD), row(ended).get("updated_at"));
        assertEquals("OPEN", row(future).get("status"));
        assertEquals(0, runBatch(true, 50));
    }

    @Test
    void deadlineClosureExcludesStartedInactiveAndAlreadyClosedPosts() {
        Long target = insert("OPEN", NOW.plusHours(1), NOW, null, null);
        Long started = insert("OPEN", NOW, NOW.minusHours(1), null, null);
        Long futureDeadline = insert("OPEN", NOW.plusHours(2), NOW.plusHours(1), null, null);
        Long closed = insert("CLOSED", NOW.plusHours(1), NOW, "MANUAL", OLD);
        Long cancelled = insert("CANCELLED", NOW.plusHours(1), NOW, null, null);
        Long ended = insert("ENDED", NOW.plusHours(1), NOW, null, null);

        assertEquals(1, runBatch(false, 50));

        Map<String, Object> targetRow = row(target);
        assertEquals("CLOSED", targetRow.get("status"));
        assertEquals("DEADLINE", targetRow.get("close_reason"));
        assertEquals(Timestamp.valueOf(NOW), targetRow.get("closed_at"));
        assertEquals(Timestamp.valueOf(NOW), targetRow.get("updated_at"));
        assertNull(targetRow.get("completed_at"));
        assertEquals(1, targetRow.get("now_participants"));

        assertEquals("OPEN", row(started).get("status"));
        assertEquals("OPEN", row(futureDeadline).get("status"));
        assertEquals("MANUAL", row(closed).get("close_reason"));
        assertEquals(Timestamp.valueOf(OLD), row(closed).get("closed_at"));
        assertEquals("CANCELLED", row(cancelled).get("status"));
        assertEquals(Timestamp.valueOf(OLD), row(ended).get("updated_at"));
        assertEquals(0, runBatch(false, 50));
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void batchesPrioritizeOverdueTimeThenIdAndLimitToFifty(boolean ending) {
        Long newer = insertTarget(ending, NOW.minusMinutes(1));
        List<Long> older = new ArrayList<>();
        for (int i = 0; i < 51; i++) {
            older.add(insertTarget(ending, NOW.minusHours(1)));
        }

        // 실제 서비스 진입점도 호출해 50건 제한과 트랜잭션 설정을 함께 검증
        int count = ending ? lifecycleService.endRecruitments() : lifecycleService.closeRecruitmentsByDeadline();
        assertEquals(50, count);
        String expectedStatus = ending ? "ENDED" : "CLOSED";
        for (int i = 0; i < 50; i++) {
            assertEquals(expectedStatus, row(older.get(i)).get("status"));
        }
        assertEquals("OPEN", row(older.get(50)).get("status"));
        assertEquals("OPEN", row(newer).get("status"));
        assertEquals(2, runBatch(ending, 50));
        assertEquals(0, runBatch(ending, 50));
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void skipsLockedPostAndProcessesItAfterLockIsReleased(boolean ending) throws Exception {
        Long locked = insertTarget(ending, NOW.minusHours(2));
        Long available = insertTarget(ending, NOW.minusHours(1));

        // 별도 커넥션으로 실제 행 잠금을 유지한 상태에서 일괄 UPDATE 실행
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            try (var statement = connection.prepareStatement("SELECT id FROM recruitments WHERE id = ? FOR UPDATE")) {
                statement.setLong(1, locked);
                try (var result = statement.executeQuery()) {
                    assertTrue(result.next());
                }
            }

            assertEquals(1, runBatch(ending, 1));
            assertEquals("OPEN", row(locked).get("status"));
            assertEquals(ending ? "ENDED" : "CLOSED", row(available).get("status"));
            assertEquals(0, runBatch(ending, 1));
            connection.commit();
        }

        assertEquals(1, runBatch(ending, 1));
        assertEquals(ending ? "ENDED" : "CLOSED", row(locked).get("status"));
        assertEquals(0, runBatch(ending, 1));
    }

    @Test
    void listProjectionPreservesViewerParticipationAndAuthorRelationship() {
        Long otherAuthor = jdbc.queryForObject("""
                INSERT INTO users (provider, oauth_id, nickname, role, status, created_at, updated_at)
                VALUES ('KAKAO', 'other-author', 'other-author', 'USER', 'ACTIVE', ?, ?)
                RETURNING id
                """, Long.class, OLD, OLD);
        Long mine = insertTarget(false, NOW.minusHours(1));
        Long noHistory = insertTarget(false, NOW.minusHours(1));
        jdbc.update("UPDATE recruitments SET author_id = ? WHERE id = ?", otherAuthor, noHistory);
        Map<Long, RecruitmentParticipationView> expected = new HashMap<>();
        expected.put(mine, RecruitmentParticipationView.MINE);
        expected.put(noHistory, RecruitmentParticipationView.NONE);

        for (RecruitmentParticipantStatus status : RecruitmentParticipantStatus.values()) {
            Long id = insertTarget(false, NOW.minusHours(1));
            jdbc.update("UPDATE recruitments SET author_id = ? WHERE id = ?", otherAuthor, id);
            jdbc.update("""
                    INSERT INTO recruitment_participants (
                        recruitment_id, user_id, role, status, joined_at, created_at, updated_at
                    ) VALUES (?, ?, 'MEMBER', ?, ?, ?, ?)
                    """, id, authorId, status.name(), OLD, OLD, OLD);
            expected.put(id, RecruitmentParticipationView.from(false, status));
        }

        Map<Long, RecruitmentParticipationView> actual = new TransactionTemplate(transactionManager).execute(tx -> {
            Map<Long, RecruitmentParticipationView> result = new HashMap<>();
            repository.findRecruitmentList(authorId, RecruitmentCategory.MEAL,
                            RecruitmentVisibility.VISIBLE, null, null, PageRequest.of(0, 10))
                    .forEach(row -> result.put(row.getRecruitment().getId(), RecruitmentParticipationView.from(
                            row.getRecruitment().getAuthor().getId().equals(authorId), row.getParticipantStatus())));
            return result;
        });

        assertEquals(expected, actual);
    }

    @Test
    void reminderIncludesEarlyClosuresAndOnlyMarksEachUpcomingActivityOnce() {
        LocalDateTime openStart = NOW.plusMinutes(10);
        LocalDateTime fullStart = NOW.plusMinutes(20);
        Long open = insert("OPEN", openStart, openStart.minusMinutes(30), null, null);
        Long full = insert("CLOSED", fullStart, fullStart.minusMinutes(30), "FULL", OLD);
        Long cancelled = insert("CANCELLED", openStart, OLD, null, null);
        Long started = insert("CLOSED", NOW.minusSeconds(1), OLD, "MANUAL", OLD);
        Long future = insert("OPEN", NOW.plusHours(1), NOW.plusMinutes(30), null, null);
        Long hidden = insert("OPEN", openStart, OLD, null, null);
        jdbc.update("UPDATE recruitments SET visibility = 'HIDDEN' WHERE id = ?", hidden);

        assertEquals(2, lifecycleService.remindUpcomingActivities());
        assertEquals(0, lifecycleService.remindUpcomingActivities());

        ZoneId zone = ZoneId.of("Asia/Seoul");
        verify(recruitmentNotifications).remindActivity(argThat(post -> post.getId().equals(open)),
                eq(openStart.atZone(zone).toOffsetDateTime()));
        verify(recruitmentNotifications).remindActivity(argThat(post -> post.getId().equals(full)),
                eq(fullStart.atZone(zone).toOffsetDateTime()));
        verifyNoMoreInteractions(recruitmentNotifications);
        assertEquals(true, row(open).get("activity_reminded"));
        assertEquals(Timestamp.valueOf(OLD), row(open).get("updated_at"));
        for (Long skipped : List.of(cancelled, started, future, hidden)) {
            assertEquals(false, row(skipped).get("activity_reminded"));
        }
    }

    @Test
    void schedulerCommitsEarlierReminderBatchAndRetriesFailedBatchOnNextRun() {
        LocalDateTime startsAt = NOW.plusMinutes(20);
        List<Long> ids = new ArrayList<>();
        for (int i = 0; i < 51; i++) {
            ids.add(insert("OPEN", startsAt, startsAt.minusMinutes(30), null, null));
        }
        Long lastId = ids.getLast();
        doThrow(new IllegalStateException("reminder failed")).doNothing().when(recruitmentNotifications)
                .remindActivity(argThat(post -> post.getId().equals(lastId)), any());
        RecruitmentScheduler scheduler = new RecruitmentScheduler(lifecycleService);

        scheduler.closeRecruitmentsByDeadline();

        assertEquals(50L, jdbc.queryForObject("SELECT count(*) FROM recruitments WHERE activity_reminded", Long.class));
        assertEquals(false, row(lastId).get("activity_reminded"));

        scheduler.closeRecruitmentsByDeadline();

        assertEquals(51L, jdbc.queryForObject("SELECT count(*) FROM recruitments WHERE activity_reminded", Long.class));
        assertEquals(true, row(lastId).get("activity_reminded"));
    }

    @Test
    void calculatedDeadlineClosesThirtyMinutesBeforeActivityAndEndsAtActivity() {
        Recruitments recruitment = Recruitments.builder().build();
        recruitment.configureSchedule(NOW.plusHours(1), NOW);
        Long id = insert("OPEN", recruitment.getActivityAt(), recruitment.getDeadlineAt(), null, null);
        TransactionTemplate tx = new TransactionTemplate(transactionManager);

        int beforeDeadline = tx.execute(status -> repository.closeRecruitmentsByDeadlineInBatch(
                NOW.plusMinutes(30).minusSeconds(1), 50));
        int atDeadline = tx.execute(status -> repository.closeRecruitmentsByDeadlineInBatch(NOW.plusMinutes(30), 50));
        assertEquals(0, beforeDeadline);
        assertEquals(1, atDeadline);
        assertEquals("CLOSED", row(id).get("status"));
        assertEquals("DEADLINE", row(id).get("close_reason"));

        int beforeActivity = tx.execute(status -> repository.endRecruitmentsInBatch(NOW.plusHours(1).minusSeconds(1), 50));
        int atActivity = tx.execute(status -> repository.endRecruitmentsInBatch(NOW.plusHours(1), 50));
        assertEquals(0, beforeActivity);
        assertEquals(1, atActivity);
        assertEquals("ENDED", row(id).get("status"));
        assertEquals(Timestamp.valueOf(NOW.plusMinutes(30)), row(id).get("closed_at"));
        assertEquals(Timestamp.valueOf(NOW.plusHours(1)), row(id).get("completed_at"));
    }

    private int runBatch(boolean ending, int batchSize) {
        return new TransactionTemplate(transactionManager).execute(status -> {
            // SKIP LOCKED가 빠지면 오래 대기하는 대신 테스트가 실패하도록 제한
            jdbc.execute("SET LOCAL lock_timeout = '200ms'");
            return ending ? repository.endRecruitmentsInBatch(NOW, batchSize)
                    : repository.closeRecruitmentsByDeadlineInBatch(NOW, batchSize);
        });
    }

    private Long insertTarget(boolean ending, LocalDateTime dueAt) {
        return ending ? insert("OPEN", dueAt, dueAt.minusHours(1), null, null)
                : insert("OPEN", NOW.plusDays(1), dueAt, null, null);
    }

    private Long insert(String status, LocalDateTime activityAt, LocalDateTime deadlineAt,
                        String closeReason, LocalDateTime closedAt) {
        return jdbc.queryForObject("""
                INSERT INTO recruitments (
                    author_id, title, category, status, visibility, activity_at, deadline_at,
                    now_participants, max_participants, created_at, updated_at, close_reason, closed_at
                ) VALUES (?, 'batch-test', 'MEAL', ?, 'VISIBLE', ?, ?, 1, 3, ?, ?, ?, ?)
                RETURNING id
                """, Long.class, authorId, status, activityAt, deadlineAt, OLD, OLD, closeReason, closedAt);
    }

    private Map<String, Object> row(Long id) {
        return jdbc.queryForMap("SELECT * FROM recruitments WHERE id = ?", id);
    }
}
