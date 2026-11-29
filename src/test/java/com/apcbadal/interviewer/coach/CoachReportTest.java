package com.apcbadal.interviewer.coach;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;

import com.apcbadal.interviewer.coach.CoachBrief.MissedPoint;
import com.apcbadal.interviewer.coach.CoachBrief.TopicResult;
import com.apcbadal.interviewer.coach.CoachBrief.Week;
import com.apcbadal.interviewer.coach.CoachReport.PlanItem;
import com.apcbadal.interviewer.coach.CoachReport.WeakArea;
import com.apcbadal.interviewer.config.InterviewerProperties;

class CoachReportTest {

    private static CoachReport report(List<PlanItem> plan) {
        return new CoachReport("Kafka is the gap this week", "You did 3 interviews.",
                List.of("Spring answers are solid"),
                List.of(new WeakArea("kafka", "lowest average", "Kafka averaged 4.2 over 5 answers", "explain rebalancing")),
                plan, "", "Two more Kafka sessions and it moves.");
    }

    @Test
    void keepsOnlyCommandsThatWork() {
        CoachReport r = report(List.of(
                new PlanItem("Kafka", "/focus kafka", "weakest"),
                new PlanItem("Rust", "/focus rust", "not in the brief"),
                new PlanItem("Anything", "/deleteme", "never suggest this"),
                new PlanItem("Mixed", "/interview", "keep it varied")))
                .withValidCommands(Set.of("kafka", "spring-boot"));
        assertEquals(List.of("/focus kafka", "", "", "/interview"), r.plan().stream().map(PlanItem::command).toList());
    }

    @Test
    void messageReadsWellAndSkipsEmptyParts() {
        String msg = report(List.of(new PlanItem("Kafka rebalancing", "/focus kafka", "weakest"))).toMessage();
        assertTrue(msg.startsWith("📈 Your week of practice\nKafka is the gap this week"));
        assertTrue(msg.contains("1. kafka: lowest average\n   Kafka averaged 4.2 over 5 answers\n   Practice: explain rebalancing"));
        assertTrue(msg.contains("• Kafka rebalancing → /focus kafka"));
        assertFalse(msg.contains("🗣"), "no speech tip when the coach left it empty");
        assertTrue(msg.endsWith("/report off stops them."));
    }

    @Test
    void briefSerialisesDatesAsTextAndTopicsCanBeFocused() {
        CoachAgent agent = new CoachAgent(null, null, new InterviewerProperties(null, null, null, null, null,
                null, null, null, new InterviewerProperties.Coach(true, "m", 0.4, 3, 0), null, "/tmp"));
        CoachBrief brief = new CoachBrief(Instant.parse("2026-11-22T12:30:00Z"), Instant.parse("2026-11-29T12:30:00Z"),
                "Backend", "5-8", List.of("kafka", "spring-boot"),
                new Week(3, 12, 6.1, 2.5, 140), new Week(1, 4, 5.0, 3.0, 132),
                List.of(new TopicResult("kafka", "tech-stack", 5, 4.2, 2, 6, 6.0)),
                List.of(new MissedPoint("ordering is per partition", 3)));
        String json = agent.toJson(brief);
        assertTrue(json.contains("\"from\":\"2026-11-22T12:30:00Z\""), json);
        assertTrue(json.contains("\"previousAverage\":6.0"));
        assertTrue(CoachAgent.knownTopics(brief).containsAll(Set.of("kafka", "spring-boot", "system-design")));
        assertFalse(brief.isEmpty());
    }

    @Test
    void parsesAReportWrappedInText() {
        CoachAgent agent = new CoachAgent(null, null, new InterviewerProperties(null, null, null, null, null,
                null, null, null, new InterviewerProperties.Coach(true, "m", 0.4, 3, 0), null, "/tmp"));
        CoachReport r = agent.parse("Here you go:\n```json\n{\"headline\":\"h\",\"summary\":\"s\",\"strengths\":[],"
                + "\"weakAreas\":[],\"plan\":[],\"speechTip\":\"\",\"encouragement\":\"e\"}\n```");
        assertEquals("h", r.headline());
        assertEquals(List.of(), r.weakAreas());
    }
}
