package com.apcbadal.interviewer.repo;

import java.time.Instant;
import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import com.apcbadal.interviewer.domain.Attempt;

public interface AttemptRepository extends JpaRepository<Attempt, Long> {

    List<Attempt> findBySessionIdOrderByIdAsc(Long sessionId);

    long countByChatIdAndCreatedAtAfter(Long chatId, Instant after);

    boolean existsByChatIdAndQuestionId(Long chatId, Long questionId);

    @Transactional
    void deleteByChatId(Long chatId);

    /** When this user last answered the question, or null if never. */
    @Query("select max(a.createdAt) from Attempt a where a.chatId = :chatId and a.questionId = :questionId")
    Instant lastAnswered(@Param("chatId") Long chatId, @Param("questionId") Long questionId);

    @Query("select distinct a.questionId from Attempt a where a.sessionId = :sessionId")
    List<Long> questionIdsInSession(@Param("sessionId") Long sessionId);

    /** Rows of [category (String), topic (String), average overall (Double), attempts (Long)], weakest first. */
    @Query("""
            select a.category, a.topic, avg(a.overall), count(a)
            from Attempt a
            where a.chatId = :chatId
            group by a.category, a.topic
            order by avg(a.overall) asc
            """)
    List<Object[]> topicStats(@Param("chatId") Long chatId);
}
