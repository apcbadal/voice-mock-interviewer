package com.apcbadal.interviewer.grading;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * Structured output the LLM returns for every answer (see prompts/grade.schema.json).
 * Scores are whole numbers from 1 to 10.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record Grade(
        int correctness,
        int depth,
        int clarity,
        int overall,
        List<String> coveredPoints,
        List<String> missedPoints,
        String feedback,
        String modelAnswer,
        String followUpQuestion) {

    public Grade {
        correctness = clamp(correctness);
        depth = clamp(depth);
        clarity = clamp(clarity);
        overall = clamp(overall);
        coveredPoints = coveredPoints == null ? List.of() : List.copyOf(coveredPoints);
        missedPoints = missedPoints == null ? List.of() : List.copyOf(missedPoints);
        feedback = feedback == null ? "" : feedback.trim();
        modelAnswer = modelAnswer == null ? "" : modelAnswer.trim();
        followUpQuestion = followUpQuestion == null ? "" : followUpQuestion.trim();
    }

    public boolean hasFollowUp() {
        return !followUpQuestion.isBlank();
    }

    public boolean hasModelAnswer() {
        return !modelAnswer.isBlank();
    }

    private static int clamp(int score) {
        return Math.max(1, Math.min(10, score));
    }
}
