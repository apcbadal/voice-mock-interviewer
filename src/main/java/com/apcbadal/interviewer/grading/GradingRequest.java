package com.apcbadal.interviewer.grading;

import java.util.List;

import com.apcbadal.interviewer.domain.Category;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.apcbadal.interviewer.domain.InterviewSession;
import com.apcbadal.interviewer.domain.Question;
import com.apcbadal.interviewer.domain.UserProfile;

/**
 * Everything the grader needs for one answer. It has no JPA entities, so it is also stored as-is
 * (jsonb) for golden-set items and few-shot examples.
 *
 * @param followUpQuestion the follow-up being answered, or null for a main question
 * @param referenceAnswer  cached ideal answer for the question, or null; when present the grader
 *                         skips writing a new model answer
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record GradingRequest(
        String role,
        String level,
        Category category,
        String topic,
        String difficulty,
        String question,
        List<String> keyPoints,
        String followUpQuestion,
        String referenceAnswer,
        String transcript) {

    public GradingRequest {
        role = role == null || role.isBlank() ? "Software engineer" : role;
        level = level == null || level.isBlank() ? "3-5" : level;
        category = category == null ? Category.TECH_STACK : category;
        keyPoints = keyPoints == null ? List.of() : List.copyOf(keyPoints);
        transcript = transcript == null ? "" : transcript;
    }

    @JsonIgnore
    public boolean isFollowUp() {
        return followUpQuestion != null && !followUpQuestion.isBlank();
    }

    @JsonIgnore
    public boolean hasReferenceAnswer() {
        return referenceAnswer != null && !referenceAnswer.isBlank();
    }

    public static GradingRequest from(InterviewSession session, UserProfile profile, String transcript) {
        Question q = session.getCurrentQuestion();
        return new GradingRequest(
                profile == null ? null : profile.roleEnum().label(),
                profile == null ? null : profile.getLevel(),
                q.categoryEnum(),
                q.getTopic(),
                q.getDifficulty(),
                q.getText(),
                q.getKeyPoints(),
                session.getFollowUpText(),
                // a cached ideal answer belongs to the main question, not to a follow-up
                session.getFollowUpText() == null ? q.getModelAnswer() : null,
                transcript);
    }
}
