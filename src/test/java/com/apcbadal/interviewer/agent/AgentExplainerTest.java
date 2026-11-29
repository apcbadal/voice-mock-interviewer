package com.apcbadal.interviewer.agent;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;

import org.junit.jupiter.api.Test;

class AgentExplainerTest {

    @Test
    void explainsADecisionStepByStep() {
        var t = new AgentTraceStore.Trace(1, "openai/gpt-oss-20b", "existing_question",
                "{\"kind\":\"EXISTING_QUESTION\",\"questionId\":123,\"reason\":\"Kafka is the weakest topic.\"}",
                "[{\"tool\":\"get_weak_topics\",\"args\":{},\"result\":\"3 practised, 1 never practised\"},"
                        + "{\"tool\":\"find_similar_questions\",\"args\":{\"topic\":\"kafka\",\"idea\":\"consumer rebalancing\"},\"result\":\"5 results\"},"
                        + "{\"tool\":\"ask_question\",\"args\":{\"questionId\":123},\"result\":\"accepted\"}]",
                3, 4200, null, Instant.now());
        String text = AgentExplainer.explain(t);
        assertTrue(text.contains("picked a saved question in 3 steps, 4 s"), text);
        assertTrue(text.contains("2. find_similar_questions (\"consumer rebalancing\") → 5 results"), text);
        assertTrue(text.contains("3. ask_question (#123) → accepted"), text);
        assertTrue(text.contains("Reason: Kafka is the weakest topic."), text);
    }

    @Test
    void explainsAFallback() {
        var t = new AgentTraceStore.Trace(2, "openai/gpt-oss-20b", "fallback", null, "[]", 1, 900,
                "NonTransientAiException: 429 - rate limit", Instant.now());
        assertTrue(AgentExplainer.explain(t).contains("standard rules picked the next step"));
    }
}
