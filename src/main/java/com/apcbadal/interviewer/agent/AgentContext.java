package com.apcbadal.interviewer.agent;

import java.util.List;

import com.apcbadal.interviewer.domain.Attempt;
import com.apcbadal.interviewer.domain.Question;
import com.apcbadal.interviewer.domain.UserProfile;
import com.apcbadal.interviewer.grading.Grade;

/**
 * What the interviewer agent knows when it decides the next step, right after an answer is graded.
 *
 * @param answeredFollowUp the follow-up text if the graded answer was to a follow-up, else null
 * @param focusTopic       stack topic the user asked to focus on (/focus kafka), or null
 * @param focusCategory    category slug the user asked to focus on (/focus system-design), or null
 */
public record AgentContext(
        long chatId,
        long sessionId,
        Long attemptId,
        UserProfile profile,
        Question currentQuestion,
        String answeredFollowUp,
        int followUpsAsked,
        int maxFollowUps,
        int questionsAsked,
        int totalQuestions,
        String currentDifficulty,
        String focusTopic,
        String focusCategory,
        Grade grade,
        List<Attempt> sessionAttempts) {

    public boolean followUpAllowed() {
        return answeredFollowUp == null && followUpsAsked < maxFollowUps;
    }

    public String level() {
        return profile == null || profile.getLevel() == null ? "3-5" : profile.getLevel();
    }
}
