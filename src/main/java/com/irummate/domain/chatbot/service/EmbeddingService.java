package com.irummate.domain.chatbot.service;

import com.openai.client.OpenAIClient;
import com.openai.models.embeddings.CreateEmbeddingResponse;
import com.openai.models.embeddings.EmbeddingCreateParams;
import com.openai.models.embeddings.EmbeddingModel;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.List;

@Service
@RequiredArgsConstructor
public class EmbeddingService {

    private final OpenAIClient openAIClient;

    public List<Float> embed(String text) {
        return embed(text, null);
    }

    private List<Float> embed(String text, FaqRequestBudget budget) {
        EmbeddingCreateParams params = EmbeddingCreateParams.builder()
                .input(text)
                .model(EmbeddingModel.TEXT_EMBEDDING_3_LARGE)
                .dimensions(1536L)
                .build();

        var client = budget == null ? openAIClient : budget.clientFor(openAIClient);
        CreateEmbeddingResponse response = client.embeddings().create(params);

        List<Float> vector = response.data().get(0).embedding();
        if (vector.size() != 1536 || vector.stream().anyMatch(value -> value == null || !Float.isFinite(value))) {
            throw new IllegalStateException("OpenAI returned an invalid 1536-dimensional embedding");
        }
        return vector;
    }

    public float[] embedToArray(String text) {
        return embedToArray(text, null);
    }

    float[] embedToArray(String text, FaqRequestBudget budget) {
        List<Float> embedding = embed(text, budget);

        float[] result = new float[embedding.size()];

        for(int i=0; i<embedding.size(); i++)
            result[i] = embedding.get(i);

        return result;
    }

    public float[] embedFaq(String question, String answer) {
        return embedToArray("질문: " + question + "\n답변: " + answer);
    }
}
