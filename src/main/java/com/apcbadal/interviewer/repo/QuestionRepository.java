package com.apcbadal.interviewer.repo;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import com.apcbadal.interviewer.domain.Question;

public interface QuestionRepository extends JpaRepository<Question, Long> {

    /** An existing question in the topic, at exactly this difficulty, that this user has never answered. */
    @Query(value = """
            SELECT q.* FROM questions q
            WHERE q.topic = :topic
              AND q.difficulty = :difficulty
              AND q.flagged_count < 2
              AND q.id NOT IN (:excluded)
              AND NOT EXISTS (SELECT 1 FROM attempts a WHERE a.chat_id = :chatId AND a.question_id = q.id)
            ORDER BY random()
            LIMIT 1
            """, nativeQuery = true)
    Optional<Question> findNeverSeen(@Param("topic") String topic,
                                     @Param("difficulty") String difficulty,
                                     @Param("chatId") Long chatId,
                                     @Param("excluded") Collection<Long> excluded);

    /** Fallback when generation fails: any never-answered question in the topic, closest difficulty first. */
    @Query(value = """
            SELECT q.* FROM questions q
            WHERE q.topic = :topic
              AND q.flagged_count < 2
              AND q.id NOT IN (:excluded)
              AND NOT EXISTS (SELECT 1 FROM attempts a WHERE a.chat_id = :chatId AND a.question_id = q.id)
            ORDER BY abs(array_position(ARRAY['easy','medium','hard'], q.difficulty)
                       - array_position(ARRAY['easy','medium','hard'], CAST(:difficulty AS text))), random()
            LIMIT 1
            """, nativeQuery = true)
    Optional<Question> findNeverSeenNearest(@Param("topic") String topic,
                                            @Param("difficulty") String difficulty,
                                            @Param("chatId") Long chatId,
                                            @Param("excluded") Collection<Long> excluded);

    /**
     * A question this user answered before and may now revise: last seen at least 5–10 days ago
     * (the gap is spread per question between minDays and maxDays), weakest score first.
     */
    @Query(value = """
            SELECT q.* FROM questions q
            JOIN (SELECT question_id, MAX(created_at) AS last_seen, MIN(overall) AS worst
                  FROM attempts
                  WHERE chat_id = :chatId AND is_follow_up = FALSE
                  GROUP BY question_id) s ON s.question_id = q.id
            WHERE q.topic = :topic
              AND q.flagged_count < 2
              AND q.id NOT IN (:excluded)
              AND s.last_seen < now() - ((:minDays + (q.id % (:maxDays - :minDays + 1))) * interval '1 day')
              AND q.difficulty = :difficulty
            ORDER BY s.worst ASC, s.last_seen ASC
            LIMIT 1
            """, nativeQuery = true)
    Optional<Question> findRevision(@Param("topic") String topic,
                                    @Param("difficulty") String difficulty,
                                    @Param("chatId") Long chatId,
                                    @Param("excluded") Collection<Long> excluded,
                                    @Param("minDays") int minDays,
                                    @Param("maxDays") int maxDays);

    /** Highest cosine similarity (0..1) between the vector and any embedded question in the topic. */
    @Query(value = """
            SELECT COALESCE(MAX(1 - (embedding <=> CAST(:vec AS vector))), 0)
            FROM questions WHERE topic = :topic AND embedding IS NOT NULL
            """, nativeQuery = true)
    double maxCosineSimilarity(@Param("topic") String topic, @Param("vec") String vectorLiteral);

    @Modifying
    @Transactional
    @Query(value = "UPDATE questions SET embedding = CAST(:vec AS vector) WHERE id = :id", nativeQuery = true)
    void setEmbedding(@Param("id") Long id, @Param("vec") String vectorLiteral);

    /** Rows of [id (Number), question_text (String)] still missing an embedding. */
    @Query(value = "SELECT id, question_text FROM questions WHERE embedding IS NULL ORDER BY id LIMIT :limit",
            nativeQuery = true)
    List<Object[]> missingEmbeddings(@Param("limit") int limit);

    /** Recent question texts for a topic, given to the LLM so it avoids repeating them. */
    @Query(value = """
            SELECT question_text FROM questions
            WHERE topic = :topic
            ORDER BY created_at DESC
            LIMIT :limit
            """, nativeQuery = true)
    List<String> recentTexts(@Param("topic") String topic, @Param("limit") int limit);

    /** Highest pg_trgm similarity (0..1) between {@code text} and any stored question in the topic. */
    @Query(value = """
            SELECT COALESCE(MAX(similarity(question_text, :text)), 0)
            FROM questions WHERE topic = :topic
            """, nativeQuery = true)
    double maxSimilarity(@Param("topic") String topic, @Param("text") String text);

    /** Nearest saved questions to a vector in a topic: rows of [id, question_text, difficulty, cosine similarity]. */
    @Query(value = """
            SELECT q.id, q.question_text, q.difficulty, 1 - (q.embedding <=> CAST(:vec AS vector)) AS sim
            FROM questions q
            WHERE q.topic = :topic AND q.embedding IS NOT NULL AND q.flagged_count < 2
            ORDER BY q.embedding <=> CAST(:vec AS vector)
            LIMIT :limit
            """, nativeQuery = true)
    List<Object[]> nearestByEmbedding(@Param("topic") String topic, @Param("vec") String vectorLiteral,
                                      @Param("limit") int limit);

    /** Same as {@link #nearestByEmbedding} by pg_trgm text similarity, for when embeddings are off. */
    @Query(value = """
            SELECT q.id, q.question_text, q.difficulty, similarity(q.question_text, :text) AS sim
            FROM questions q
            WHERE q.topic = :topic AND q.flagged_count < 2
            ORDER BY sim DESC
            LIMIT :limit
            """, nativeQuery = true)
    List<Object[]> nearestByText(@Param("topic") String topic, @Param("text") String text, @Param("limit") int limit);

    @Query("select q.category, q.topic, count(q) from Question q group by q.category, q.topic order by q.category, q.topic")
    List<Object[]> topicCounts();
}
