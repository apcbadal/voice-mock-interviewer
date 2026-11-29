package com.apcbadal.interviewer.agent;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import com.fasterxml.jackson.databind.ObjectMapper;

/** Every agent decision, with the full tool-call trace as jsonb (agent_decisions). Read back by /why. */
@Repository
public class AgentTraceStore {

    /** One stored decision. outcome: follow_up, existing_question, new_question or fallback. */
    public record Trace(long id, String model, String outcome, String decisionJson, String traceJson,
                        int rounds, int millis, String error, Instant createdAt) {
    }

    private final JdbcTemplate jdbc;
    private final ObjectMapper json = new ObjectMapper();

    public AgentTraceStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void save(long chatId, long sessionId, Long attemptId, String model, String outcome,
                     Map<String, Object> decision, List<Map<String, Object>> trace, int rounds, long millis,
                     String error) {
        try {
            jdbc.update("INSERT INTO agent_decisions (chat_id, session_id, attempt_id, model, outcome, decision, "
                            + "trace, rounds, millis, error) VALUES (?, ?, ?, ?, ?, ?::jsonb, ?::jsonb, ?, ?, ?)",
                    chatId, sessionId, attemptId, model, outcome,
                    decision == null ? null : json.writeValueAsString(decision),
                    json.writeValueAsString(trace), rounds, (int) millis, error);
        } catch (Exception e) {
            // a lost trace must never break the interview
            org.slf4j.LoggerFactory.getLogger(AgentTraceStore.class).warn("Could not save agent trace: {}", e.getMessage());
        }
    }

    /** Part of /deleteme. */
    public void deleteByChatId(long chatId) {
        jdbc.update("DELETE FROM agent_decisions WHERE chat_id = ?", chatId);
    }

    public Optional<Trace> latest(long chatId) {
        return jdbc.query("SELECT id, model, outcome, decision::text AS decision, trace::text AS trace, rounds, millis, "
                        + "error, created_at FROM agent_decisions WHERE chat_id = ? ORDER BY id DESC LIMIT 1",
                (rs, i) -> new Trace(rs.getLong("id"), rs.getString("model"), rs.getString("outcome"),
                        rs.getString("decision"), rs.getString("trace"), rs.getInt("rounds"), rs.getInt("millis"),
                        rs.getString("error"), toInstant(rs.getTimestamp("created_at"))),
                chatId).stream().findFirst();
    }

    private static Instant toInstant(Timestamp ts) {
        return ts == null ? null : ts.toInstant();
    }
}
