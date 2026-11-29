package com.apcbadal.interviewer.repo;

import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.transaction.annotation.Transactional;

import com.apcbadal.interviewer.domain.InterviewSession;
import com.apcbadal.interviewer.domain.SessionState;

public interface SessionRepository extends JpaRepository<InterviewSession, Long> {

    Optional<InterviewSession> findFirstByChatIdAndStateNotOrderByIdDesc(Long chatId, SessionState state);

    @Transactional
    void deleteByChatId(Long chatId);
}
