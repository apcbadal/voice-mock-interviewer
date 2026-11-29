package com.apcbadal.interviewer.grading;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.Test;

class SpeechMetricsTest {

    @Test
    void countsSingleWordAndPhraseFillers() {
        String t = "Um, so basically HashMap uses buckets, uh, and you know, it actually resizes.";
        assertEquals(5, SpeechMetrics.fillerCount(t)); // um, basically, uh, you know, actually
    }

    @Test
    void doesNotCountFillerInsideOtherWords() {
        assertEquals(0, SpeechMetrics.fillerCount("The umbrella factual answer"));
    }

    @Test
    void wordsPerMinute() {
        assertEquals(120, SpeechMetrics.wordsPerMinute("one two three four five six seven eight nine ten", 5));
        assertNull(SpeechMetrics.wordsPerMinute("typed answer", null));
    }
}
