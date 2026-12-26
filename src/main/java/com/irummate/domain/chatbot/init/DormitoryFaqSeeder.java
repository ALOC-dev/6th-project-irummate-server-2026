package com.irummate.domain.chatbot.init;

import com.irummate.domain.chatbot.entity.DormitoryFaq;
import com.irummate.domain.chatbot.entity.FaqCategory;
import com.irummate.domain.chatbot.repository.DormitoryFaqRepository;
import com.irummate.domain.chatbot.service.EmbeddingService;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

@Component
@RequiredArgsConstructor
public class DormitoryFaqSeeder {

    private static final String SEED_RESOURCE = "chatbot/faq-seed.json";
    private static final Pattern SOURCE_KEY = Pattern.compile("[a-z0-9][a-z0-9._-]{0,99}");

    private final DormitoryFaqRepository dormitoryFaqRepository;
    private final EmbeddingService embeddingService;
    private final JsonMapper jsonMapper;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate writeTransaction;

    public synchronized int seedIfEmpty() throws IOException {
        if (dormitoryFaqRepository.count() > 0) {
            return 0;
        }

        List<FaqSeed> seeds;
        try (var input = new ClassPathResource(SEED_RESOURCE).getInputStream()) {
            seeds = jsonMapper.readValue(input, new TypeReference<List<FaqSeed>>() {});
        }
        validate(seeds);

        List<DormitoryFaq> faqs = new ArrayList<>(seeds.size());
        for (FaqSeed seed : seeds) {
            float[] embedding = embeddingService.embedFaq(seed.question(), seed.answer());
            faqs.add(DormitoryFaq.builder()
                    .sourceKey(seed.sourceKey())
                    .category(seed.category())
                    .question(seed.question())
                    .answer(seed.answer())
                    .embedding(embedding)
                    .build());
        }
        return writeTransaction.execute(status -> {
            // Serialize the empty-table check and insert with concurrent FAQ writes.
            jdbc.execute("LOCK TABLE dormitory_faq IN SHARE ROW EXCLUSIVE MODE");
            if (dormitoryFaqRepository.count() > 0) {
                return 0;
            }
            dormitoryFaqRepository.saveAll(faqs);
            return faqs.size();
        });
    }

    private static void validate(List<FaqSeed> seeds) {
        if (seeds == null || seeds.isEmpty()) {
            throw new IllegalStateException(SEED_RESOURCE + " must contain FAQ entries");
        }

        var sourceKeys = new HashSet<String>();
        var questions = new HashSet<String>();
        for (int index = 0; index < seeds.size(); index++) {
            FaqSeed seed = seeds.get(index);
            if (seed == null || seed.category() == null
                    || seed.question() == null || seed.question().isBlank() || seed.question().length() > 500
                    || seed.answer() == null || seed.answer().isBlank()
                    || !questions.add(seed.question().strip())) {
                throw new IllegalStateException("Invalid or duplicate FAQ at entry " + (index + 1));
            }
            String key = seed.sourceKey();
            if (key != null && (!SOURCE_KEY.matcher(key).matches() || !sourceKeys.add(key))) {
                throw new IllegalStateException("Invalid or duplicate FAQ sourceKey at entry " + (index + 1));
            }
        }
    }

    private record FaqSeed(String sourceKey, FaqCategory category, String question, String answer) {}
}
