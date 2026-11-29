package com.apcbadal.interviewer.coach;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;

/** The weekly insight: numbers come from SQL, the model can't add its own. */
class CoachPracticeTest {

    private final CoachBrief.Practice practice = new CoachBrief.Practice(4, 2, 3, "weekdays around 9:15 pm",
            "kafka", 4.8, "MANUAL", true);

    @Test
    void practiceBlockShowsTheNumbersAndOneTip() {
        String block = CoachReport.practiceBlock(practice);
        assertTrue(block.contains("Sessions: 4 this week (2 the week before)"), block);
        assertTrue(block.contains("Streak: 3 days in a row"), block);
        assertTrue(block.contains("Best time: weekdays around 9:15 pm"), block);
        assertTrue(block.contains("Weakest topic: kafka (average 4.8/10)"), block);
        assertTrue(block.contains("Smart suggest"), "manual user with a learned best time gets pointed at Smart");
    }

    @Test
    void tipsFollowTheSituation() {
        assertTrue(CoachReport.practiceTip(new CoachBrief.Practice(1, 1, 0, null, null, null, "OFF", false)).contains("/reminders"));
        assertTrue(CoachReport.practiceTip(new CoachBrief.Practice(1, 3, 0, null, null, null, "SMART_AUTO", true))
                .startsWith("Fewer sessions"));
        assertEquals("Start next week with /focus kafka.",
                CoachReport.practiceTip(new CoachBrief.Practice(3, 3, 2, null, "kafka", 5.0, "SMART_SUGGEST", true)));
    }

    @Test
    void sentencesWithNumbersNotInTheBriefAreDropped() {
        Set<String> known = CoachReport.numbersIn("{\"sessionsThisWeek\":4,\"average\":6.43,\"streakDays\":3}");
        assertTrue(known.contains("6.4") && known.contains("6") && known.contains("4"));
        String text = "You did 4 sessions. That is 40% more than usual. Keep the 3-day streak.";
        assertEquals("You did 4 sessions. Keep the 3-day streak.", CoachReport.onlyKnown(text, known));

        CoachReport r = new CoachReport("Up 25% this week", "Average 6.4, nice.", List.of(), List.of(), List.of(),
                "", "Great work on 4 sessions!");
        CoachReport cleaned = r.withKnownNumbers(known);
        assertEquals("", cleaned.headline());
        assertEquals("Average 6.4, nice.", cleaned.summary());
        assertEquals("Great work on 4 sessions!", cleaned.encouragement());
    }

    @Test
    void messageStartsWithPracticeHabitsWhenGiven() {
        CoachReport r = new CoachReport("A steady week", "", List.of(), List.of(), List.of(), "", "");
        String msg = r.toMessage(practice);
        assertTrue(msg.indexOf("🗓 Practice habits") > msg.indexOf("A steady week"));
        assertFalse(r.toMessage().contains("Practice habits"));
    }
}
