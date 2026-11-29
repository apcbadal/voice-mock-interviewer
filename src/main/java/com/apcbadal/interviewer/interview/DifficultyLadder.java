package com.apcbadal.interviewer.interview;

import java.util.List;

/**
 * Adaptive difficulty within one interview: start gentle, climb when answers are good, step back when they're not.
 * <pre>
 *   level   start    ceiling
 *   0-2     easy     medium
 *   3-5     easy     hard
 *   5-8     easy     hard
 *   8+      medium   hard
 * </pre>
 * After each graded main answer: overall >= 7 moves up one rung, overall <= 4 moves down one, otherwise stays.
 */
public final class DifficultyLadder {

    static final List<String> RUNGS = List.of("easy", "medium", "hard");

    private DifficultyLadder() {
    }

    public static String start(String level) {
        return "8+".equals(level) ? "medium" : "easy";
    }

    static String ceiling(String level) {
        return "0-2".equals(level) ? "medium" : "hard";
    }

    /** Rungs the next question may use: the current one or one step either way, never above the ceiling. */
    public static List<String> allowedNext(String current, String level) {
        int i = Math.max(0, RUNGS.indexOf(current == null ? start(level) : current));
        int max = RUNGS.indexOf(ceiling(level));
        return RUNGS.subList(Math.max(0, i - 1), Math.min(max, i + 1) + 1);
    }

    public static String next(String current, String level, int overall) {
        int i = Math.max(0, RUNGS.indexOf(current == null ? start(level) : current));
        int max = RUNGS.indexOf(ceiling(level));
        if (overall >= 7) {
            i = Math.min(i + 1, max);
        } else if (overall <= 4) {
            i = Math.max(i - 1, 0);
        }
        return RUNGS.get(i);
    }
}
