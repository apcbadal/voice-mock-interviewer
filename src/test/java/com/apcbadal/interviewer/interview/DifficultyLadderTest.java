package com.apcbadal.interviewer.interview;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class DifficultyLadderTest {

    @Test
    void startsGentle() {
        assertEquals("easy", DifficultyLadder.start("0-2"));
        assertEquals("easy", DifficultyLadder.start("5-8"));
        assertEquals("medium", DifficultyLadder.start("8+"));
    }

    @Test
    void climbsOnGoodAnswersAndStopsAtCeiling() {
        assertEquals("medium", DifficultyLadder.next("easy", "5-8", 8));
        assertEquals("hard", DifficultyLadder.next("medium", "5-8", 7));
        assertEquals("hard", DifficultyLadder.next("hard", "5-8", 10));
        assertEquals("medium", DifficultyLadder.next("medium", "0-2", 9)); // juniors cap at medium
    }

    @Test
    void stepsBackOnWeakAnswersAndHoldsOnAverageOnes() {
        assertEquals("medium", DifficultyLadder.next("hard", "5-8", 3));
        assertEquals("easy", DifficultyLadder.next("easy", "5-8", 2));
        assertEquals("medium", DifficultyLadder.next("medium", "5-8", 6));
    }
}
