package com.apcbadal.interviewer.tutor;

import java.time.Instant;
import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

public interface TutorRepository extends JpaRepository<TutorQuestion, Long> {

    long countByChatIdAndCreatedAtAfter(Long chatId, Instant after);

    @Transactional
    void deleteByChatId(Long chatId);

    /** Answer to an earlier question with the same meaning (cosine >= threshold) asked at the same level. */
    @Query(value = """
            SELECT answer FROM tutor_questions
            WHERE embedding IS NOT NULL
              AND level = :level
              AND 1 - (embedding <=> CAST(:vec AS vector)) >= :threshold
            ORDER BY embedding <=> CAST(:vec AS vector)
            LIMIT 1
            """, nativeQuery = true)
    List<String> findSimilarAnswer(@Param("vec") String vectorLiteral, @Param("level") String level,
                                   @Param("threshold") double threshold);

    @Modifying
    @Transactional
    @Query(value = "UPDATE tutor_questions SET embedding = CAST(:vec AS vector) WHERE id = :id", nativeQuery = true)
    void setEmbedding(@Param("id") Long id, @Param("vec") String vectorLiteral);
}
