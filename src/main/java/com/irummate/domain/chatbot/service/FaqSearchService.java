package com.irummate.domain.chatbot.service;

import com.irummate.domain.chatbot.repository.DormitoryFaqRepository;
import com.irummate.domain.chatbot.repository.FaqSearchResult;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.Arrays;
import java.util.List;

@Service
@RequiredArgsConstructor
public class FaqSearchService {

    private final EmbeddingService embeddingService;
    private final DormitoryFaqRepository dormitoryFaqRepository;

    public List<FaqSearchResult> search(String question) {
        return search(question, null);
    }

    List<FaqSearchResult> search(String question, FaqRequestBudget budget) {
        float[] embedding = budget == null ? embeddingService.embedToArray(question)
                : embeddingService.embedToArray(question, budget);
        if (budget != null) {
            budget.check();
        }

        String queryVector = Arrays.toString(embedding);

        return dormitoryFaqRepository.findTop3ByEmbedding(queryVector);
    }
}
