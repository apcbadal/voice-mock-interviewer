package com.apcbadal.interviewer.orchestration;

import java.util.List;

import com.apcbadal.interviewer.agent.AgentContext;
import com.apcbadal.interviewer.domain.Attempt;
import com.apcbadal.interviewer.domain.InterviewSession;
import com.apcbadal.interviewer.domain.UserProfile;
import com.apcbadal.interviewer.grading.Grade;
import com.apcbadal.interviewer.grading.GradingRequest;
import com.apcbadal.interviewer.interview.DifficultyLadder;

/**
 * The only places context crosses from one agent to another. Each agent gets the smallest typed
 * package it needs, so what it can be influenced by is decided here, not by whatever is in scope.
 *
 * <pre>
 *   answer ──► Grader       gets: question, key points, transcript, level        (never the Interviewer's reasoning)
 *   grade  ──► Interviewer  gets: the grade, interview progress, this session      (decides the next step)
 *   week   ──► Coach        gets: aggregated scores and missed points for 7 days   (see CoachBriefBuilder)
 * </pre>
 */
public final class Handoffs {

    private Handoffs() {
    }

    /**
     * Grader input. Built only from the question bank, the profile and the transcript. The Interviewer's
     * reasons, its note to the candidate and its tool trace are never passed, so the grade can't be
     * nudged by why a question was chosen. GraderIsolationTest keeps it that way.
     */
    public static GradingRequest toGrader(InterviewSession session, UserProfile profile, String transcript) {
        return GradingRequest.from(session, profile, transcript);
    }

    /** Interviewer input: the Grader's verdict plus where the interview stands. */
    public static AgentContext toInterviewer(InterviewSession session, UserProfile profile, Grade grade,
                                             Long attemptId, List<Attempt> sessionAttempts, int maxFollowUps) {
        return new AgentContext(session.getChatId(), session.getId(), attemptId, profile,
                session.getCurrentQuestion(), session.getFollowUpText(), session.getFollowUpsAsked(),
                maxFollowUps, session.getQuestionsAsked(), session.getTotalQuestions(),
                session.getDifficulty() != null ? session.getDifficulty() : DifficultyLadder.start(profile.getLevel()),
                session.getTopic(), session.getFocusCategory(), grade, sessionAttempts);
    }
}
