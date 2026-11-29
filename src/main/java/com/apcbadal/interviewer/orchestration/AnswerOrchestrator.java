package com.apcbadal.interviewer.orchestration;

import java.util.Optional;

import org.springframework.stereotype.Component;

import com.apcbadal.interviewer.agent.AgentDecision;
import com.apcbadal.interviewer.agent.InterviewerAgent;
import com.apcbadal.interviewer.config.InterviewerProperties;
import com.apcbadal.interviewer.domain.Attempt;
import com.apcbadal.interviewer.domain.InterviewSession;
import com.apcbadal.interviewer.domain.Question;
import com.apcbadal.interviewer.domain.UserProfile;
import com.apcbadal.interviewer.grading.AnswerGrader;
import com.apcbadal.interviewer.grading.Grade;
import com.apcbadal.interviewer.grading.SpeechMetrics;
import com.apcbadal.interviewer.repo.AttemptRepository;
import com.apcbadal.interviewer.repo.QuestionRepository;

/**
 * Runs one answer through the agents in order: the Grader scores it, the result is saved, then the
 * Interviewer decides what comes next. The two steps are separate calls so the caller can show the
 * score to the user before the Interviewer starts thinking.
 *
 * Neither agent calls the other. Everything they exchange goes through {@link Handoffs}.
 */
@Component
public class AnswerOrchestrator {

    /** The Grader's result for one answer, as saved. */
    public record GradedTurn(Grade grade, int promptVersion, Attempt attempt, int fillers, Integer wordsPerMinute) {
    }

    private final AnswerGrader grader;
    private final InterviewerAgent interviewer;
    private final AttemptRepository attempts;
    private final QuestionRepository questions;
    private final int maxFollowUps;

    public AnswerOrchestrator(AnswerGrader grader, InterviewerAgent interviewer, AttemptRepository attempts,
                              QuestionRepository questions, InterviewerProperties props) {
        this.grader = grader;
        this.interviewer = interviewer;
        this.attempts = attempts;
        this.questions = questions;
        this.maxFollowUps = props.bot().maxFollowUps();
    }

    /** Step 1: Grader. Scores the answer and saves the attempt. */
    public GradedTurn grade(InterviewSession session, UserProfile profile, String transcript, Integer durationSec) {
        AnswerGrader.Graded graded = grader.grade(Handoffs.toGrader(session, profile, transcript));
        Grade grade = graded.grade();
        cacheModelAnswer(session, grade);

        Attempt attempt = new Attempt(session, transcript, durationSec);
        attempt.applyGrade(grade, graded.promptVersion());
        int fillers = SpeechMetrics.fillerCount(transcript);
        Integer wpm = SpeechMetrics.wordsPerMinute(transcript, durationSec);
        attempt.applySpeechMetrics(fillers, wpm);
        attempt = attempts.save(attempt);
        return new GradedTurn(grade, graded.promptVersion(), attempt, fillers, wpm);
    }

    /**
     * Step 2: Interviewer. Empty means the rules decide instead: agent off, no profile, the last
     * question of the interview, or the agent failed.
     */
    public Optional<AgentDecision> nextStep(InterviewSession session, UserProfile profile, GradedTurn turn) {
        if (!interviewer.enabled() || profile == null || session.getQuestionsAsked() >= session.getTotalQuestions()) {
            return Optional.empty();
        }
        return interviewer.decide(Handoffs.toInterviewer(session, profile, turn.grade(), turn.attempt().getId(),
                attempts.findBySessionIdOrderByIdAsc(session.getId()), maxFollowUps));
    }

    /**
     * The Grader writes a model answer when the question has none cached. Saving it means the
     * "Ideal answer" button answers instantly and later gradings of this question skip that work.
     */
    private void cacheModelAnswer(InterviewSession session, Grade grade) {
        Question q = session.getCurrentQuestion();
        if (session.getFollowUpText() != null || !grade.hasModelAnswer() || q.getModelAnswer() != null) {
            return;
        }
        q.setModelAnswer(grade.modelAnswer());
        questions.save(q);
    }
}
