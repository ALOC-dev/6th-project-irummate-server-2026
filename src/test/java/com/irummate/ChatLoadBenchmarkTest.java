package com.irummate;

import com.google.firebase.FirebaseApp;
import com.google.firebase.messaging.BatchResponse;
import com.google.firebase.messaging.FirebaseMessaging;
import com.google.firebase.messaging.Message;
import com.google.firebase.messaging.SendResponse;
import com.irummate.domain.chat.service.ChatDelivery;
import com.irummate.domain.recruitment.dto.RecruitmentCreateRequestDto;
import com.irummate.domain.recruitment.entity.RecruitmentCategory;
import com.irummate.domain.recruitment.service.RecruitmentParticipationService;
import com.irummate.domain.recruitment.service.RecruitmentService;
import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.util.ReflectionTestUtils;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@EnabledIfSystemProperty(named = "chat.load.enabled", matches = "true")
class ChatLoadBenchmarkTest extends SecurityIntegrationSupport {
    @Autowired RecruitmentService recruitmentService;
    @Autowired RecruitmentParticipationService participation;
    @Autowired EntityManagerFactory entityManagerFactory;
    @Autowired ChatDelivery delivery;
    @MockitoBean FirebaseApp firebaseApp;
    @MockitoBean FirebaseMessaging firebase;

    @TempDir Path output;

    @Test
    void runK6() throws Exception {
        // Hibernate's test schema does not have the partial indexes from migration-notifications.sql.
        jdbc.execute("CREATE INDEX idx_push_jobs_pending ON push_jobs (next_attempt_at, id) WHERE status = 'PENDING'");
        jdbc.execute("CREATE INDEX idx_push_jobs_expired_leases ON push_jobs (lease_expires_at, id) WHERE status = 'PROCESSING'");
        var success = mock(SendResponse.class);
        when(success.isSuccessful()).thenReturn(true);
        when(firebase.sendEach(anyList())).thenAnswer(call ->
                successfulBatch(call.<List<Message>>getArgument(0).size(), success));
        // The SDK hides multicast recipients. The scheduler reads only the responses for its input batch.
        var multicastSuccess = successfulBatch(500, success);
        when(firebase.sendEachForMulticast(any())).thenReturn(multicastSuccess);
        int users = Integer.getInteger("chat.load.users", 200);
        int seconds = Integer.getInteger("chat.load.seconds", 20);
        int repeats = Integer.getInteger("chat.load.repeats", 3);
        boolean single = Boolean.getBoolean("chat.load.single");
        boolean compare = Boolean.getBoolean("chat.load.compare");
        String label = System.getProperty("chat.load.label", "baseline");
        boolean singleFirst = false;
        for (var scenario : System.getProperty("chat.load.scenarios", "2,10,hot").split(",")) {
            int roomSize = scenario.equals("hot") ? 10 : Integer.parseInt(scenario);
            assertThat(users % roomSize).isZero();
            var rates = scenario.equals("hot") ? "10" : System.getProperty("chat.load.rates", "10,25,50");
            for (var rate : rates.split(",")) {
                var modes = compare ? List.of(singleFirst, !singleFirst) : List.of(single);
                for (boolean mode : modes) {
                    if (compare) ReflectionTestUtils.setField(delivery, "singleSubscription", mode);
                    String caseLabel = compare ? label + (mode ? "-single" : "-dual") : label;
                    measure(caseLabel, scenario, rate, users, roomSize, seconds, repeats, mode);
                }
                singleFirst = !singleFirst;
            }
        }
    }

    private void measure(String label, String scenario, String rate, int users, int roomSize,
                         int seconds, int repeats, boolean single) throws Exception {
        var reportDirectory = Path.of("build", "chat-load", label);
        Files.createDirectories(reportDirectory);
        jdbc.execute("TRUNCATE users RESTART IDENTITY CASCADE");
        Path fixture = output.resolve("fixture.json");
        Files.writeString(fixture, json.writeValueAsString(Map.of("port", port, "users", fixture(users, roomSize))));
        var name = scenario + "-" + rate;
        var log = reportDirectory.resolve(name + ".json");
        var process = new ProcessBuilder(System.getProperty("chat.load.k6"), "run", "--quiet",
                "src/test/resources/chat/chat-load.js");
        process.environment().putAll(Map.of("CHAT_FIXTURE", fixture.toAbsolutePath().toString(),
                "CHAT_RATE", rate, "CHAT_SECONDS", Integer.toString(seconds), "CHAT_SINGLE", Boolean.toString(single),
                "CHAT_REPEAT", Integer.toString(repeats), "CHAT_HOT", Boolean.toString(scenario.equals("hot"))));
        process.redirectOutput(log.toFile());
        process.redirectError(reportDirectory.resolve(name + ".stderr.log").toFile());
        var statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        statistics.setStatisticsEnabled(true);
        statistics.clear();
        var child = process.start();
        try {
            assertThat(child.waitFor(10, TimeUnit.MINUTES)).as("k6 finished: %s", log).isTrue();
            // Non-zero for a delivery threshold is useful data. A startup error has no valid summary.
            var summary = json.readTree(Files.readString(log));
            assertThat(summary.path("chat_sent").path("count").asInt()).as("k6 messages: %s", log).isPositive();
            Files.writeString(reportDirectory.resolve(name + ".server.json"),
                    json.writeValueAsString(Map.of("hibernatePreparedStatements", statistics.getPrepareStatementCount(),
                            "storedMessages", jdbc.queryForObject("SELECT count(*) FROM chat_messages", Long.class),
                            "queuedPushJobs", jdbc.queryForObject("SELECT count(*) FROM push_jobs", Long.class),
                            "sentPushJobs", jdbc.queryForObject("SELECT count(*) FROM push_jobs WHERE status = 'SENT'", Long.class),
                            "pushJobDelayP95Ms", jdbc.queryForObject("""
                                    SELECT COALESCE(percentile_cont(0.95) WITHIN GROUP (
                                        ORDER BY EXTRACT(epoch FROM (finished_at - created_at)) * 1000), 0)
                                    FROM push_jobs WHERE status = 'SENT'
                                    """, Double.class),
                            "k6Exit", child.exitValue())));
        } finally {
            if (child.isAlive()) child.destroyForcibly();
            statistics.setStatisticsEnabled(false);
        }
    }

    private BatchResponse successfulBatch(int size, SendResponse success) {
        var batch = mock(BatchResponse.class);
        when(batch.getResponses()).thenReturn(Collections.nCopies(size, success));
        return batch;
    }

    private List<Map<String, Object>> fixture(int count, int roomSize) {
        var now = LocalDateTime.now(ZoneId.of("Asia/Seoul"));
        var sessions = new ArrayList<UUID>(count);
        for (int id = 1; id <= count; id++) {
            jdbc.update("""
                    INSERT INTO users(id, oauth_id, nickname, role, status, created_at, updated_at)
                    VALUES (?, ?, ?, 'USER', 'ACTIVE', now(), now())
                    """, id, "load-" + id, "load-" + id);
            var session = UUID.randomUUID();
            jdbc.update("""
                    INSERT INTO login_sessions(id, user_id, refresh_token_hash, expires_at, created_at)
                    VALUES (?, ?, ?, ?, ?)
                    """, session, id, "load-" + session, now.plusHours(2), now);
            jdbc.update("""
                    INSERT INTO push_devices(installation_id, login_session_id, platform, fcm_token, updated_at)
                    VALUES (?, ?, 'ANDROID', ?, now())
                    """, UUID.randomUUID(), session, "load-" + session);
            sessions.add(session);
        }
        var fixtures = new ArrayList<Map<String, Object>>(count);
        for (long first = 1; first <= count; first += roomSize) {
            long room = roomSize == 2 ? matchRoom(first) : recruitmentRoom(first, roomSize, now);
            for (long id = first; id < first + roomSize; id++) {
                fixtures.add(Map.of("id", id, "roomId", room, "publicId", hashIds.encode(id),
                        "token", access(id, sessions.get((int) id - 1))));
            }
        }
        return fixtures;
    }

    private long matchRoom(long first) {
        var match = jdbc.queryForObject("""
                INSERT INTO match_requests(user_low_id, user_high_id, user_low_status, user_high_status,
                    match_percentage, created_at) VALUES (?, ?, 'HEART', 'HEART', 90, now()) RETURNING match_request_id
                """, Long.class, first, first + 1);
        return chatService.createChatRoomIfNotExists(match).getId();
    }

    private long recruitmentRoom(long first, int size, LocalDateTime now) {
        long recruitment = recruitmentService.createRecruitment(first, RecruitmentCreateRequestDto.builder()
                .category(RecruitmentCategory.MEAL).title("load room").place("campus")
                .activityAt(now.plusDays(1)).maxParticipants(size - 1).build()).getRecruitmentId();
        for (long id = first + 1; id < first + size; id++) {
            participation.joinRecruitment(id, recruitment);
        }
        return jdbc.queryForObject("SELECT id FROM chat_rooms WHERE recruitment_id = ?", Long.class, recruitment);
    }
}
