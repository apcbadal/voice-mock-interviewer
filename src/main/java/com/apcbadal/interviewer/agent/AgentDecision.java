package com.apcbadal.interviewer.agent;

import com.apcbadal.interviewer.domain.Question;

/**
 * The step the agent chose. Exactly one of {@code followUp} or {@code question} is set.
 *
 * @param noteToCandidate optional one-line explanation shown above the next question
 * @param reason          the agent's reasoning, stored in the trace and shown by /why
 */
public record AgentDecision(Kind kind, String followUp, Question question, String noteToCandidate, String reason) {

    public enum Kind { FOLLOW_UP, EXISTING_QUESTION, NEW_QUESTION }

    public static AgentDecision followUp(String text, String reason) {
        return new AgentDecision(Kind.FOLLOW_UP, text, null, null, reason);
    }

    public static AgentDecision question(Question q, boolean generated, String note, String reason) {
        return new AgentDecision(generated ? Kind.NEW_QUESTION : Kind.EXISTING_QUESTION, null, q, note, reason);
    }
}
