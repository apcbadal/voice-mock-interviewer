package com.apcbadal.interviewer.grading;

import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Delivery metrics computed locally (deterministic, no LLM needed).
 * "like" and "so" are left out on purpose: they are too often used correctly.
 */
public final class SpeechMetrics {

    private static final List<Pattern> FILLERS = List.of(
            "um+", "uh+", "erm?", "ah+", "hmm+",
            "basically", "actually", "literally",
            "you know", "i mean", "kind of", "sort of")
            .stream()
            .map(f -> Pattern.compile("\\b" + f + "\\b"))
            .toList();

    private SpeechMetrics() {
    }

    public static int fillerCount(String transcript) {
        if (transcript == null || transcript.isBlank()) {
            return 0;
        }
        String text = transcript.toLowerCase(Locale.ROOT);
        int count = 0;
        for (Pattern p : FILLERS) {
            Matcher m = p.matcher(text);
            while (m.find()) {
                count++;
            }
        }
        return count;
    }

    public static int wordCount(String transcript) {
        if (transcript == null || transcript.isBlank()) {
            return 0;
        }
        return transcript.trim().split("\\s+").length;
    }

    /** @return words per minute, or null when duration is unknown (typed answers). */
    public static Integer wordsPerMinute(String transcript, Integer durationSec) {
        if (durationSec == null || durationSec <= 0) {
            return null;
        }
        return (int) Math.round(wordCount(transcript) * 60.0 / durationSec);
    }

    /** Short human hint about pace; interviews tend to feel comfortable around 120–160 wpm. */
    public static String paceHint(Integer wpm) {
        if (wpm == null) {
            return "";
        }
        if (wpm < 100) {
            return "a bit slow, try fewer pauses";
        }
        if (wpm > 175) {
            return "fast, slow down on key points";
        }
        return "good pace";
    }
}
