package com.irummate.domain.chatbot.repository;

import com.irummate.domain.chatbot.dto.AdminFaqDtos.Item;
import com.irummate.domain.chatbot.entity.DormitoryFaq;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface DormitoryFaqRepository
        extends JpaRepository<DormitoryFaq, Long> {

    List<DormitoryFaq> findAllByIsActiveTrue();

    boolean existsByIsActiveTrueAndEmbeddingIsNotNull();

    @Query("""
            SELECT new com.irummate.domain.chatbot.dto.AdminFaqDtos$Item(
                faq.id, faq.sourceKey, faq.category, faq.question, faq.answer, faq.isActive)
            FROM DormitoryFaq faq ORDER BY faq.id
            """)
    List<Item> findAdminItems();

    List<DormitoryFaq> findAllBySourceKeyIn(Collection<String> sourceKeys);

    Optional<DormitoryFaq> findBySourceKey(String sourceKey);

    @Modifying
    @Query(value = """
            INSERT INTO dormitory_faq (source_key, category, question, answer, is_active, embedding)
            VALUES (:sourceKey, :category, :question, :answer, true, CAST(:embedding AS vector))
            ON CONFLICT (source_key) DO NOTHING
            """, nativeQuery = true)
    int insertIfSourceKeyAbsent(@Param("sourceKey") String sourceKey, @Param("category") String category,
                                @Param("question") String question, @Param("answer") String answer,
                                @Param("embedding") String embedding);

    @Modifying
    @Query("UPDATE DormitoryFaq faq SET faq.isActive = :active WHERE faq.id = :id")
    int updateActive(@Param("id") long id, @Param("active") boolean active);

    @Query(value = """
            SELECT
                id,
                question,
                answer,
                embedding <-> CAST(:queryVector AS vector) AS distance
            FROM dormitory_faq
            WHERE is_active = true
              AND embedding IS NOT NULL
            ORDER BY embedding <-> CAST(:queryVector AS vector)
            LIMIT 3
            """, nativeQuery = true)
    List<FaqSearchResult> findTop3ByEmbedding(
            @Param("queryVector") String queryVector
    );
}
