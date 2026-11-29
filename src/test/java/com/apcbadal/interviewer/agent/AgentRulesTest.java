package com.apcbadal.interviewer.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Field;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.Test;

import com.apcbadal.interviewer.domain.Category;
import com.apcbadal.interviewer.domain.Question;
import com.apcbadal.interviewer.domain.Role;
import com.apcbadal.interviewer.domain.StackItem;
import com.apcbadal.interviewer.domain.UserProfile;
import com.apcbadal.interviewer.grading.Grade;

/** The agent's hard limits, checked without any model. */
class AgentRulesTest {

    private static final Instant NOW = Instant.parse("2026-11-29T06:00:00Z");
    private static final Grade GOOD = new Grade(8, 7, 8, 8, List.of(), List.of("idempotence"), "Good.", "", "");

    static Question question(long id, String topic, Category category, String difficulty) {
        Question q = Question.generated(topic, category, difficulty, "Question " + id, List.of("a", "b"), 1L);
        try {
            Field f = Question.class.getDeclaredField("id");
            f.setAccessible(true);
            f.set(q, id);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
        return q;
    }

    static UserProfile profile(Role role, String level) {
        UserProfile p = new UserProfile(42L, "Anshuman");
        p.setRole(role);
        p.setLevel(level);
        return p;
    }

    static AgentContext ctx(String answeredFollowUp, int followUpsAsked, String difficulty, String level,
                            String focusTopic, String focusCategory, Role role) {
        return new AgentContext(42L, 7L, 100L, profile(role, level),
                question(1, "kafka", Category.TECH_STACK, difficulty), answeredFollowUp, followUpsAsked, 1,
                2, 10, difficulty, focusTopic, focusCategory, GOOD, List.of());
    }

    static AgentContext ctx() {
        return ctx(null, 0, "medium", "5-8", null, null, Role.BACKEND);
    }

    @Test
    void difficultyMovesAtMostOneStepAndRespectsTheCeiling() {
        assertEquals(List.of("easy", "medium", "hard"), AgentRules.allowedDifficulties(ctx()));
        assertEquals(List.of("easy", "medium"), AgentRules.allowedDifficulties(ctx(null, 0, "easy", "5-8", null, null, Role.BACKEND)));
        // 0-2 years tops out at medium
        assertEquals(List.of("easy", "medium"), AgentRules.allowedDifficulties(ctx(null, 0, "medium", "0-2", null, null, Role.BACKEND)));
    }

    @Test
    void oneFollowUpPerQuestionAndNeverAFollowUpOnAFollowUp() {
        assertTrue(AgentRules.checkFollowUp(ctx(), "How would you make it idempotent?").isEmpty());
        assertTrue(AgentRules.checkFollowUp(ctx(null, 1, "medium", "5-8", null, null, Role.BACKEND), "Why?").isPresent());
        assertTrue(AgentRules.checkFollowUp(ctx("an earlier follow-up", 1, "medium", "5-8", null, null, Role.BACKEND), "Why?").isPresent());
        assertTrue(AgentRules.checkFollowUp(ctx(), " ").isPresent());
        assertTrue(AgentRules.checkFollowUp(ctx(), "x".repeat(AgentRules.MAX_FOLLOW_UP_CHARS + 1)).isPresent());
    }

    @Test
    void savedQuestionsAreCheckedForRepeatsFocusAndDifficulty() {
        Question ok = question(5, "react", Category.TECH_STACK, "hard");
        assertEquals(Optional.empty(), AgentRules.checkQuestion(ctx(), ok, List.of(2L, 3L), null, 5, NOW));

        assertHas(AgentRules.checkQuestion(ctx(), ok, List.of(5L), null, 5, NOW), "already asked");
        assertHas(AgentRules.checkQuestion(ctx(), question(1, "kafka", Category.TECH_STACK, "medium"), List.of(), null, 5, NOW),
                "already asked");
        assertHas(AgentRules.checkQuestion(ctx(), ok, List.of(), NOW.minus(Duration.ofDays(2)), 5, NOW), "less than 5 days");
        assertTrue(AgentRules.checkQuestion(ctx(), ok, List.of(), NOW.minus(Duration.ofDays(9)), 5, NOW).isEmpty(),
                "revision after the repeat gap is fine");

        AgentContext easy = ctx(null, 0, "easy", "5-8", null, null, Role.BACKEND);
        assertHas(AgentRules.checkQuestion(easy, ok, List.of(), null, 5, NOW), "difficulty hard is not allowed");

        AgentContext kafkaFocus = ctx(null, 0, "medium", "5-8", "kafka", "tech-stack", Role.BACKEND);
        assertHas(AgentRules.checkQuestion(kafkaFocus, ok, List.of(), null, 5, NOW), "focus on kafka");

        AgentContext designFocus = ctx(null, 0, "medium", "5-8", null, "system-design", Role.BACKEND);
        assertHas(AgentRules.checkQuestion(designFocus, ok, List.of(), null, 5, NOW), "stay in that category");
        assertTrue(AgentRules.checkQuestion(designFocus, question(9, "system-design", Category.SYSTEM_DESIGN, "medium"),
                List.of(), null, 5, NOW).isEmpty());
    }

    @Test
    void generationMustFitTheStackTheRoleAndTheFocus() {
        List<StackItem> stack = List.of(new StackItem(42L, "kafka", "Kafka", Category.TECH_STACK, 1),
                new StackItem(42L, "react", "React", Category.TECH_STACK, 2));
        assertTrue(AgentRules.checkGeneration(ctx(), "react", Category.TECH_STACK, "hard", stack).isEmpty());
        assertHas(AgentRules.checkGeneration(ctx(), "golang", Category.TECH_STACK, "medium", stack), "not in the candidate's stack");
        assertTrue(AgentRules.checkGeneration(ctx(), "system-design", Category.SYSTEM_DESIGN, "medium", stack).isEmpty(),
                "system design is part of a Backend interview");
        assertHas(AgentRules.checkGeneration(ctx(), "caching", Category.SYSTEM_DESIGN, "medium", stack), "must be \"system-design\"");
        // a Backend interview has no product-management questions
        assertHas(AgentRules.checkGeneration(ctx(), "product", Category.PRODUCT, "medium", stack), "not part of this role");
        assertHas(AgentRules.checkGeneration(ctx(), "react", Category.TECH_STACK, "extreme", stack), "difficulty must be");
        // /focus golang works even when golang isn't in the stack
        AgentContext goFocus = ctx(null, 0, "medium", "5-8", "golang", "language", Role.BACKEND);
        assertTrue(AgentRules.checkGeneration(goFocus, "golang", Category.LANGUAGE, "medium", stack).isEmpty());
        assertHas(AgentRules.checkGeneration(goFocus, "react", Category.TECH_STACK, "medium", stack), "focus on golang");
    }

    @Test
    void contextMessageGivesTheAgentWhatItNeedsToStart() {
        String msg = InterviewerAgent.contextMessage(ctx());
        assertTrue(msg.contains("question 2 of 10"));
        assertTrue(msg.contains("Allowed for the next question: [easy, medium, hard]"));
        assertTrue(msg.contains("A follow-up is allowed."));
        assertTrue(msg.contains("overall 8"));
        assertTrue(msg.contains("Missed: idempotence"));
    }

    private static void assertHas(Optional<String> problem, String fragment) {
        assertTrue(problem.isPresent() && problem.get().contains(fragment),
                "expected a problem containing '" + fragment + "' but got " + problem);
    }
}
