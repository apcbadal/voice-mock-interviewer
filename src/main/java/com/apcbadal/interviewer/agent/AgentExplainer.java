package com.apcbadal.interviewer.agent;

import java.util.Map;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/** Turns a stored agent trace into the /why message. */
public final class AgentExplainer {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Map<String, String> OUTCOME = Map.of(
            "follow_up", "asked a follow-up",
            "existing_question", "picked a saved question",
            "new_question", "wrote a new question");

    private AgentExplainer() {
    }

    public static String explain(AgentTraceStore.Trace t) {
        StringBuilder sb = new StringBuilder("🧭 How the last step was chosen\n\n");
        if ("fallback".equals(t.outcome())) {
            sb.append("The interviewer agent couldn't decide (").append(t.error())
                    .append("), so the standard rules picked the next step.\n");
        } else {
            sb.append("The interviewer agent (").append(t.model()).append(") ")
                    .append(OUTCOME.getOrDefault(t.outcome(), t.outcome())).append(" in ")
                    .append(t.rounds()).append(t.rounds() == 1 ? " step" : " steps").append(", ")
                    .append(Math.max(1, Math.round(t.millis() / 1000.0))).append(" s.\n");
        }
        try {
            JsonNode trace = JSON.readTree(t.traceJson());
            if (trace.isArray() && !trace.isEmpty()) {
                sb.append("\nTools it used:\n");
                int n = 1;
                for (JsonNode step : trace) {
                    sb.append(n++).append(". ").append(step.path("tool").asText());
                    JsonNode args = step.path("args");
                    if (args.has("idea")) {
                        sb.append(" (\"").append(args.path("idea").asText()).append("\")");
                    } else if (args.has("questionId")) {
                        sb.append(" (#").append(args.path("questionId").asText()).append(")");
                    }
                    sb.append(" → ").append(step.path("result").asText()).append("\n");
                }
            }
            if (t.decisionJson() != null) {
                String reason = JSON.readTree(t.decisionJson()).path("reason").asText("");
                if (!reason.isBlank()) {
                    sb.append("\nReason: ").append(reason);
                }
            }
        } catch (Exception e) {
            sb.append("\n(The trace couldn't be read.)");
        }
        return sb.toString();
    }
}
