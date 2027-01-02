package com.irummate.domain.chatbot.service;

import com.irummate.global.logging.Operations;
import com.irummate.domain.chatbot.dto.AdminFaqDtos.AddResponse;
import com.irummate.domain.chatbot.dto.AdminFaqDtos.ListResponse;
import com.irummate.domain.chatbot.dto.AdminFaqDtos.NewFaq;
import com.irummate.domain.chatbot.entity.DormitoryFaq;
import com.irummate.domain.chatbot.repository.DormitoryFaqRepository;
import com.irummate.global.exception.BusinessException;
import com.irummate.global.exception.ErrorCode;
import com.openai.errors.OpenAIException;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class AdminFaqService {
    private final DormitoryFaqRepository repository;
    private final EmbeddingService embeddings;
    private final TransactionTemplate writeTransaction;

    @Transactional(readOnly = true)
    public ListResponse list() {
        return new ListResponse(repository.findAdminItems());
    }

    public AddResponse add(List<NewFaq> faqs) {
        // A consistent key order prevents overlapping batches from taking conflicting row locks in reverse order.
        var requested = new TreeMap<String, NewFaq>();
        for (NewFaq faq : faqs) {
            NewFaq previous = requested.putIfAbsent(faq.sourceKey(), faq);
            if (previous != null && !previous.equals(faq)) {
                throw sourceKeyConflict(faq.sourceKey());
            }
        }

        var existing = repository.findAllBySourceKeyIn(requested.keySet()).stream()
                .collect(Collectors.toMap(DormitoryFaq::getSourceKey, Function.identity()));
        existing.forEach((key, faq) -> requireSameContent(requested.get(key), faq));

        var pending = new ArrayList<PendingFaq>();
        try {
            for (NewFaq faq : requested.values()) {
                if (!existing.containsKey(faq.sourceKey())) {
                    pending.add(new PendingFaq(faq, Arrays.toString(embeddings.embedFaq(faq.question(), faq.answer()))));
                }
            }
        } catch (OpenAIException exception) {
            Operations.failure("OPENAI_AdminFaqService", exception);
            throw new IllegalStateException("FAQ embedding request failed", exception);
        }

        if (pending.isEmpty()) {
            return new AddResponse(0, faqs.size());
        }

        return writeTransaction.execute(status -> {
            int added = 0;
            for (PendingFaq entry : pending) {
                NewFaq faq = entry.faq();
                int inserted = repository.insertIfSourceKeyAbsent(faq.sourceKey(), faq.category().name(),
                        faq.question(), faq.answer(), entry.embedding());
                if (inserted == 0) {
                    requireSameContent(faq, repository.findBySourceKey(faq.sourceKey()).orElseThrow());
                }
                added += inserted;
            }
            return new AddResponse(added, faqs.size() - added);
        });
    }

    @Transactional
    public void changeActive(long id, boolean active) {
        if (repository.updateActive(id, active) == 0) {
            throw new BusinessException(ErrorCode.NOT_FOUND_FAQ);
        }
    }

    private void requireSameContent(NewFaq request, DormitoryFaq existing) {
        if (request.category() != existing.getCategory()
                || !request.question().equals(existing.getQuestion()) || !request.answer().equals(existing.getAnswer())) {
            throw sourceKeyConflict(request.sourceKey());
        }
    }

    private BusinessException sourceKeyConflict(String sourceKey) {
        return new BusinessException(ErrorCode.UPDATE_CONFLICT, "같은 FAQ 키에 다른 내용이 지정되어 있습니다: " + sourceKey);
    }

    private record PendingFaq(NewFaq faq, String embedding) {
    }
}
