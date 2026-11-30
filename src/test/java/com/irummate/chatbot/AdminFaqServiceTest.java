package com.irummate.chatbot;

import com.irummate.domain.chatbot.dto.AdminFaqDtos.AddResponse;
import com.irummate.domain.chatbot.dto.AdminFaqDtos.NewFaq;
import com.irummate.domain.chatbot.entity.DormitoryFaq;
import com.irummate.domain.chatbot.entity.FaqCategory;
import com.irummate.domain.chatbot.repository.DormitoryFaqRepository;
import com.irummate.domain.chatbot.service.AdminFaqService;
import com.irummate.domain.chatbot.service.EmbeddingService;
import com.irummate.global.exception.BusinessException;
import com.irummate.global.exception.ErrorCode;
import com.openai.errors.OpenAIException;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class AdminFaqServiceTest {
    private final DormitoryFaqRepository repository = mock(DormitoryFaqRepository.class);
    private final EmbeddingService embeddings = mock(EmbeddingService.class);
    private final PlatformTransactionManager manager = mock(PlatformTransactionManager.class);
    private final AdminFaqService service = new AdminFaqService(repository, embeddings, new TransactionTemplate(manager));

    @Test
    void skipsExistingKeysWithoutReembeddingDeactivatedFaqs() {
        var faq = new NewFaq("legacy-01", FaqCategory.FACILITY, "Q", "A");
        when(repository.findAllBySourceKeyIn(any())).thenReturn(List.of(saved(faq)));

        assertThat(service.add(List.of(faq))).isEqualTo(new AddResponse(0, 1));
        verifyNoInteractions(embeddings, manager);
    }

    @Test
    void validatesExistingContentBeforeCallingEmbedding() {
        var faq = new NewFaq("dorm-01", FaqCategory.FACILITY, "Q", "New answer");
        var old = new NewFaq(faq.sourceKey(), faq.category(), faq.question(), "Original answer");
        when(repository.findAllBySourceKeyIn(any())).thenReturn(List.of(saved(old)));

        assertThatThrownBy(() -> service.add(List.of(faq))).isInstanceOfSatisfying(BusinessException.class,
                exception -> assertThat(exception.getErrorCode()).isEqualTo(ErrorCode.UPDATE_CONFLICT));
        verifyNoInteractions(embeddings, manager);
    }

    @Test
    void rejectsDifferentContentForTheSameKeyInOneRequest() {
        var first = new NewFaq("dorm-01", FaqCategory.FACILITY, "Q", "A1");
        var second = new NewFaq("dorm-01", FaqCategory.FACILITY, "Q", "A2");

        assertThatThrownBy(() -> service.add(List.of(first, second))).isInstanceOfSatisfying(BusinessException.class,
                exception -> assertThat(exception.getErrorCode()).isEqualTo(ErrorCode.UPDATE_CONFLICT));
        verifyNoInteractions(repository, embeddings, manager);
    }

    @Test
    void handlesIdenticalConcurrentInsertionAsSkipped() {
        var faq = new NewFaq("dorm-01", FaqCategory.FACILITY, "Q", "A");
        var transaction = new SimpleTransactionStatus();
        when(manager.getTransaction(any())).thenReturn(transaction);
        when(embeddings.embedFaq("Q", "A")).thenReturn(new float[]{0.5f});
        when(repository.findBySourceKey(faq.sourceKey())).thenReturn(Optional.of(saved(faq)));

        assertThat(service.add(List.of(faq))).isEqualTo(new AddResponse(0, 1));
        verify(repository).insertIfSourceKeyAbsent(faq.sourceKey(), "FACILITY", "Q", "A", "[0.5]");
        verify(manager).commit(transaction);
    }

    @Test
    void failsBeforeOpeningWriteTransactionWhenEmbeddingFails() {
        var first = new NewFaq("dorm-01", FaqCategory.FACILITY, "Q1", "A1");
        var second = new NewFaq("dorm-02", FaqCategory.FACILITY, "Q2", "A2");
        when(embeddings.embedFaq("Q1", "A1")).thenReturn(new float[]{0.5f});
        when(embeddings.embedFaq("Q2", "A2")).thenThrow(new OpenAIException("provider payload"));

        assertThatThrownBy(() -> service.add(List.of(first, second)))
                .isInstanceOf(IllegalStateException.class).hasMessage("FAQ embedding request failed");
        verifyNoInteractions(manager);
    }

    private DormitoryFaq saved(NewFaq faq) {
        return DormitoryFaq.builder().sourceKey(faq.sourceKey()).category(faq.category())
                .question(faq.question()).answer(faq.answer()).isActive(false).build();
    }
}
