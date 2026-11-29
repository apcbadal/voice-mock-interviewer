package com.apcbadal.interviewer.coach;

import java.time.Instant;
import java.util.List;

/**
 * Everything the Coach sees: one user's results for a period, already aggregated. No transcripts,
 * no question text and nothing from the Interviewer or the Grader's reasoning; only outcomes.
 * Stored as jsonb with each report, so a report can always be traced back to its inputs.
 */
public record CoachBrief(
        Instant from,
        Instant to,
        String role,
        String yearsOfExperience,
        List<String> stackTopics,
        Week thisWeek,
        Week previousWeek,
        List<TopicResult> topics,
        List<MissedPoint> recurringMissedPoints) {

    /** Totals for one week. averageScore is null when there were no answers. */
    public record Week(int interviews, int answers, Double averageScore, Double fillerWordsPerAnswer,
                       Integer wordsPerMinute) {
    }

    /**
     * One topic this week. previousAverage covers the 4 weeks before, null if the topic is new.
     */
    public record TopicResult(String topic, String category, int answers, double average, int lowest, int highest,
                              Double previousAverage) {
    }

    /** A missed key point and how many answers this week missed it. */
    public record MissedPoint(String point, int times) {
    }

    public boolean isEmpty() {
        return thisWeek == null || thisWeek.answers() == 0;
    }
}
