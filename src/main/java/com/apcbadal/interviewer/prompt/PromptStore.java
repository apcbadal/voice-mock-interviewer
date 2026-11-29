package com.apcbadal.interviewer.prompt;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/** Prompt versions in Postgres. The live version of each prompt is cached and refreshed every few minutes. */
@Repository
public class PromptStore {

    private static final String COLUMNS = "id, name, version, status, system_prompt, examples::text AS examples, "
            + "response_schema::text AS response_schema, notes, created_at, activated_at";

    private final JdbcTemplate jdbc;
    private final ConcurrentHashMap<String, PromptVersion> activeCache = new ConcurrentHashMap<>();

    public PromptStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** The live version. Fails loudly if there is none, since grading can't work without it. */
    public PromptVersion active(String name) {
        return activeCache.computeIfAbsent(name, n -> jdbc.query(
                        "SELECT " + COLUMNS + " FROM prompt_versions WHERE name = ? AND status = 'active'",
                        PromptStore::map, n)
                .stream().findFirst()
                .orElseThrow(() -> new IllegalStateException("No active '" + n + "' prompt in prompt_versions")));
    }

    public Optional<PromptVersion> find(String name, int version) {
        return jdbc.query("SELECT " + COLUMNS + " FROM prompt_versions WHERE name = ? AND version = ?",
                PromptStore::map, name, version).stream().findFirst();
    }

    public List<PromptVersion> list(String name) {
        return jdbc.query("SELECT " + COLUMNS + " FROM prompt_versions WHERE name = ? ORDER BY version DESC",
                PromptStore::map, name);
    }

    /** Candidates that have never been evaluated, oldest first. */
    public List<PromptVersion> candidatesWithoutEval(String name) {
        return jdbc.query("SELECT " + COLUMNS + " FROM prompt_versions p WHERE name = ? AND status = 'candidate' "
                        + "AND NOT EXISTS (SELECT 1 FROM eval_runs r WHERE r.prompt_version_id = p.id) ORDER BY version",
                PromptStore::map, name);
    }

    @Transactional
    public PromptVersion addCandidate(String name, String systemPrompt, String examplesJson, String schemaJson,
                                      String notes, long createdBy) {
        Integer next = jdbc.queryForObject(
                "SELECT COALESCE(MAX(version), 0) + 1 FROM prompt_versions WHERE name = ?", Integer.class, name);
        jdbc.update("INSERT INTO prompt_versions (name, version, status, system_prompt, examples, response_schema, "
                        + "notes, created_by) VALUES (?, ?, 'candidate', ?, ?::jsonb, ?::jsonb, ?, ?)",
                name, next, systemPrompt, examplesJson, schemaJson, notes, createdBy);
        return find(name, next).orElseThrow();
    }

    /** Makes this version live and retires the previous one, in one transaction. */
    @Transactional
    public void activate(String name, int version) {
        jdbc.update("UPDATE prompt_versions SET status = 'retired' WHERE name = ? AND status = 'active'", name);
        int changed = jdbc.update("UPDATE prompt_versions SET status = 'active', activated_at = now() "
                + "WHERE name = ? AND version = ?", name, version);
        if (changed != 1) {
            throw new IllegalArgumentException("No " + name + " prompt v" + version);
        }
        activeCache.remove(name);
    }

    /** Picks up changes made directly in the database. */
    @Scheduled(fixedDelayString = "PT5M", initialDelayString = "PT5M")
    public void refresh() {
        activeCache.clear();
    }

    private static PromptVersion map(ResultSet rs, int row) throws SQLException {
        return new PromptVersion(
                rs.getLong("id"),
                rs.getString("name"),
                rs.getInt("version"),
                rs.getString("status"),
                rs.getString("system_prompt"),
                rs.getString("examples"),
                rs.getString("response_schema"),
                rs.getString("notes"),
                instant(rs.getTimestamp("created_at")),
                instant(rs.getTimestamp("activated_at")));
    }

    private static Instant instant(Timestamp ts) {
        return ts == null ? null : ts.toInstant();
    }
}
