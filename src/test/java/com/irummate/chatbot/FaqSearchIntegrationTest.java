package com.irummate.chatbot;

import com.irummate.domain.chatbot.dto.AdminFaqDtos.AddResponse;
import com.irummate.domain.chatbot.dto.AdminFaqDtos.Item;
import com.irummate.domain.chatbot.dto.AdminFaqDtos.NewFaq;
import com.irummate.domain.chatbot.entity.DormitoryFaq;
import com.irummate.domain.chatbot.entity.FaqCategory;
import com.irummate.domain.chatbot.repository.DormitoryFaqRepository;
import com.irummate.domain.chatbot.repository.FaqSearchResult;
import com.irummate.domain.chatbot.service.AdminFaqService;
import com.irummate.domain.chatbot.service.EmbeddingService;
import com.irummate.domain.chatbot.service.FaqDailyQuota;
import com.irummate.domain.chatbot.service.FaqLimitException;
import com.irummate.domain.chatbot.service.FaqSearchService;
import com.irummate.global.exception.BusinessException;
import com.irummate.global.exception.ErrorCode;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestComponent;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

import java.util.List;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@SpringBootTest(classes = FaqSearchIntegrationTest.TestConfig.class,
        webEnvironment = SpringBootTest.WebEnvironment.NONE,
        properties = {"spring.jpa.hibernate.ddl-auto=create-drop",
                "faq.ask.user-daily-limit=2", "faq.ask.service-daily-limit=3"})
@Transactional
class FaqSearchIntegrationTest {

    // 앱 전체를 스캔하지 않아 Seeder 및 실제 OpenAI 호출을 실행하지 않는다.
    @TestComponent
    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    @EntityScan(basePackageClasses = DormitoryFaq.class)
    @EnableJpaRepositories(basePackageClasses = DormitoryFaqRepository.class)
    @Import({FaqSearchService.class, AdminFaqService.class, FaqDailyQuota.class})
    static class TestConfig {
        @Bean
        @ServiceConnection
        PostgreSQLContainer postgres() {
            return new PostgreSQLContainer(
                    DockerImageName.parse("pgvector/pgvector:pg17").asCompatibleSubstituteFor("postgres"))
                    .withInitScript("db/test-init.sql");
        }

        @Bean
        Clock clock() {
            return Clock.fixed(Instant.parse("2026-12-26T14:59:50Z"), ZoneOffset.UTC);
        }
    }

    @Autowired
    private FaqSearchService searchService;

    @Autowired
    private AdminFaqService adminFaqService;

    @Autowired
    private TransactionTemplate transaction;

    @Autowired
    private DormitoryFaqRepository repository;

    @Autowired private FaqDailyQuota quota;
    @Autowired private JdbcTemplate jdbc;

    @MockitoBean
    private EmbeddingService embeddingService;

    @Test
    void cleanupAtSeoulMidnightRemovesOldUserAndServiceCountsButKeepsTodaysQuota() {
        quota.reserve(21L); // 23:59:50 KST
        quota.deleteExpiredUsage();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM faq_daily_usage", Long.class)).isEqualTo(2);

        var midnight = Clock.fixed(Instant.parse("2026-12-26T15:00:00Z"), ZoneOffset.UTC);
        var nextDay = new FaqDailyQuota(jdbc, midnight, 2, 3);
        nextDay.reserve(21L);
        nextDay.deleteExpiredUsage();
        nextDay.deleteExpiredUsage();

        assertThat(jdbc.queryForList("SELECT user_scope FROM faq_daily_usage ORDER BY user_scope", Long.class))
                .containsExactly(0L, 21L);
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM faq_daily_usage WHERE usage_date = DATE '2026-12-27' AND used_count = 1
                """, Long.class)).isEqualTo(2);
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void concurrentDailyReservationsRespectBothLimitsAndRollbackOnGlobalDenial() throws Exception {
        try (var executor = Executors.newFixedThreadPool(3)) {
            var start = new CountDownLatch(1);
            var reservations = List.of(21L, 21L, 21L).stream().map(userId -> executor.submit(() -> {
                if (!start.await(10, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("test start timed out");
                }
                try {
                    quota.reserve(userId);
                    return null;
                } catch (FaqLimitException exception) {
                    assertThat(exception.getRetryAfterSeconds()).isEqualTo(10);
                    return exception.getErrorCode();
                }
            })).toList();
            start.countDown();
            var results = new java.util.ArrayList<ErrorCode>();
            for (var reservation : reservations) {
                results.add(reservation.get(10, TimeUnit.SECONDS));
            }
            assertThat(results).containsExactlyInAnyOrder(null, null, ErrorCode.FAQ_USER_DAILY_LIMIT_EXCEEDED);
            quota.reserve(22L);
            assertThatThrownBy(() -> quota.reserve(23L)).isInstanceOfSatisfying(FaqLimitException.class,
                    exception -> assertThat(exception.getErrorCode()).isEqualTo(ErrorCode.FAQ_DAILY_LIMIT_EXCEEDED));
            assertThat(jdbc.queryForObject("SELECT used_count FROM faq_daily_usage WHERE user_scope = 0", Integer.class))
                    .isEqualTo(3);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM faq_daily_usage WHERE user_scope = 23", Long.class))
                    .isZero();
        } finally {
            jdbc.update("DELETE FROM faq_daily_usage");
        }
    }

    @Test
    void returnsTopThreeByL2DistanceAndExcludesInactiveAndMissingEmbeddings() {
        String question = "기숙사에 친구 데려와도 돼?";
        when(embeddingService.embedToArray(question)).thenReturn(vector(1, 0));

        DormitoryFaq nearest = faq("외부 친구나 방문객이 기숙사에 들어와도 되나요?", vector(1, 1), true);
        DormitoryFaq second = faq("두 번째 FAQ", vector(3, 0), true);
        DormitoryFaq third = faq("세 번째 FAQ", vector(-2, 4), true);
        repository.saveAllAndFlush(List.of(
                faq("Top-3 밖의 FAQ", vector(7, 0), true), third, second, nearest,
                faq("비활성 FAQ", vector(1, 0), false), faq("임베딩 없는 FAQ", null, true)));

        List<FaqSearchResult> results = searchService.search(question);

        assertThat(results).extracting(FaqSearchResult::getId)
                .containsExactly(nearest.getId(), second.getId(), third.getId());
        assertThat(results).extracting(FaqSearchResult::getDistance).containsExactly(1.0, 2.0, 5.0);
        assertThat(results.getFirst().getQuestion()).isEqualTo(nearest.getQuestion());
        assertThat(results.getFirst().getAnswer()).isEqualTo(nearest.getAnswer());
        // 두 번째 벡터의 cosine 거리가 더 가깝지만 L2에서는 첫 번째가 먼저 나와야 한다.
        verify(embeddingService).embedToArray(question);
    }

    @Test
    void returnsAvailableResultsWhenFewerThanThreeMatch() {
        when(embeddingService.embedToArray("질문")).thenReturn(vector(1, 0));
        DormitoryFaq faq = repository.saveAndFlush(faq("한 개의 FAQ", vector(1, 0), true));

        assertThat(searchService.search("질문")).extracting(FaqSearchResult::getId)
                .containsExactly(faq.getId());
    }

    @Test
    void returnsEmptyWhenNoSearchableFaqExists() {
        when(embeddingService.embedToArray("질문")).thenReturn(vector(1, 0));
        repository.saveAllAndFlush(List.of(
                faq("비활성 FAQ", vector(1, 0), false), faq("임베딩 없는 FAQ", null, true)));

        assertThat(searchService.search("질문")).isEmpty();
    }

    @Test
    void addsFaqOnceAndTogglesItsSearchVisibilityWithoutChangingLegacyFaq() {
        var legacy = repository.saveAndFlush(faq("기존 FAQ", vector(3, 0), true));
        var added = new NewFaq("dorm-test-01", FaqCategory.FACILITY, "추가 질문", "추가 답변");
        when(embeddingService.embedFaq(added.question(), added.answer())).thenReturn(vector(1, 0));
        when(embeddingService.embedToArray(added.question())).thenReturn(vector(1, 0));

        assertThat(adminFaqService.add(List.of(added))).isEqualTo(new AddResponse(1, 0));
        assertThat(adminFaqService.add(List.of(added))).isEqualTo(new AddResponse(0, 1));
        assertThat(adminFaqService.list().faqs()).extracting(Item::sourceKey).containsExactly(null, added.sourceKey());
        long addedId = adminFaqService.list().faqs().getLast().id();
        assertThat(searchService.search(added.question())).extracting(FaqSearchResult::getId)
                .containsExactly(addedId, legacy.getId());

        adminFaqService.changeActive(addedId, false);
        assertThat(searchService.search(added.question())).extracting(FaqSearchResult::getId).containsExactly(legacy.getId());

        adminFaqService.changeActive(addedId, true);
        assertThat(searchService.search(added.question())).extracting(FaqSearchResult::getId)
                .containsExactly(addedId, legacy.getId());
        verify(embeddingService).embedFaq(added.question(), added.answer());
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void rollsBackTheBatchWhenAKeyWasClaimedDuringEmbedding() {
        var first = new NewFaq("faq-race-01", FaqCategory.FACILITY, "첫 질문", "첫 답변");
        var second = new NewFaq("faq-race-02", FaqCategory.FACILITY, "둘째 질문", "둘째 답변");
        when(embeddingService.embedFaq(first.question(), first.answer())).thenReturn(vector(1, 0));
        when(embeddingService.embedFaq(second.question(), second.answer())).thenAnswer(invocation -> {
            transaction.executeWithoutResult(status -> repository.saveAndFlush(DormitoryFaq.builder()
                    .sourceKey(second.sourceKey()).category(second.category()).question(second.question())
                    .answer("다른 요청의 답변").embedding(vector(1, 0)).build()));
            return vector(1, 0);
        });

        try {
            assertThatThrownBy(() -> adminFaqService.add(List.of(first, second)))
                    .isInstanceOfSatisfying(BusinessException.class,
                            exception -> assertThat(exception.getErrorCode()).isEqualTo(ErrorCode.UPDATE_CONFLICT));
            assertThat(repository.findBySourceKey(first.sourceKey())).isEmpty();
            assertThat(repository.findBySourceKey(second.sourceKey())).isPresent()
                    .get().extracting(DormitoryFaq::getAnswer).isEqualTo("다른 요청의 답변");
        } finally {
            repository.findBySourceKey(first.sourceKey()).ifPresent(repository::delete);
            repository.findBySourceKey(second.sourceKey()).ifPresent(repository::delete);
        }
    }

    private DormitoryFaq faq(String question, float[] embedding, boolean active) {
        return DormitoryFaq.builder()
                .category(FaqCategory.FACILITY)
                .question(question)
                .answer("테스트 답변: " + question)
                .isActive(active)
                .embedding(embedding)
                .build();
    }

    private float[] vector(float first, float second) {
        float[] vector = new float[1536];
        vector[0] = first;
        vector[1] = second;
        return vector;
    }
}
