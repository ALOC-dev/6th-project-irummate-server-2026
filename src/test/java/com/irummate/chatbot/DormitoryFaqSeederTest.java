package com.irummate.chatbot;

import com.irummate.domain.chatbot.entity.DormitoryFaq;
import com.irummate.domain.chatbot.init.DormitoryFaqSeeder;
import com.irummate.domain.chatbot.repository.DormitoryFaqRepository;
import com.irummate.domain.chatbot.service.EmbeddingService;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

class DormitoryFaqSeederTest {
    private final DormitoryFaqRepository repository = mock(DormitoryFaqRepository.class);
    private final EmbeddingService embeddings = mock(EmbeddingService.class);
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final TransactionTemplate transaction = mock(TransactionTemplate.class);
    private final DormitoryFaqSeeder seeder =
            new DormitoryFaqSeeder(repository, embeddings, JsonMapper.builder().build(), jdbc, transaction);

    @Test
    void seeds44FaqsWithExistingSourceKeysAndEmbeddings() throws Exception {
        var vector = new float[1536];
        when(embeddings.embedFaq(anyString(), anyString())).thenReturn(vector);
        when(transaction.execute(any())).thenAnswer(invocation ->
                invocation.<TransactionCallback<Integer>>getArgument(0).doInTransaction(new SimpleTransactionStatus()));

        assertThat(seeder.seedIfEmpty()).isEqualTo(44);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<DormitoryFaq>> rows = ArgumentCaptor.forClass(List.class);
        verify(repository).saveAll(rows.capture());
        assertThat(rows.getValue()).hasSize(44).allSatisfy(faq -> {
            assertThat(faq.isActive()).isTrue();
            assertThat(faq.getEmbedding()).isSameAs(vector);
        });
        assertThat(rows.getValue().subList(0, 25)).allSatisfy(faq -> assertThat(faq.getSourceKey()).isNull());
        assertThat(rows.getValue().subList(25, 44))
                .extracting(DormitoryFaq::getSourceKey)
                .doesNotHaveDuplicates()
                .allSatisfy(key -> assertThat(key).startsWith("dorm-faq-20261120-"));
        verify(embeddings, times(44)).embedFaq(anyString(), anyString());
    }

    @Test
    void skipsAnyNonemptyDatabase() throws Exception {
        when(repository.count()).thenReturn(44L);

        assertThat(seeder.seedIfEmpty()).isZero();

        verify(repository).count();
        verifyNoMoreInteractions(repository);
        verifyNoInteractions(embeddings);
    }

    @Test
    void doesNotSaveAnyFaqWhenEmbeddingFailsPartway() {
        when(embeddings.embedFaq(anyString(), anyString()))
                .thenReturn(new float[1536])
                .thenThrow(new IllegalStateException("embedding failed"));

        assertThatThrownBy(seeder::seedIfEmpty).hasMessage("embedding failed");

        verify(repository).count();
        verifyNoMoreInteractions(repository);
        verifyNoInteractions(jdbc, transaction);
    }
}
