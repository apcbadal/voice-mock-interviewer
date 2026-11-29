package com.apcbadal.interviewer.evals;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import com.apcbadal.interviewer.evals.EvalModel.EvalItem;
import com.apcbadal.interviewer.evals.EvalModel.EvalRun;
import com.apcbadal.interviewer.evals.EvalModel.HumanScores;
import com.apcbadal.interviewer.evals.EvalModel.Thresholds;
import com.apcbadal.interviewer.grading.GradingRequest;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;

/** Golden set (eval_items), eval runs (eval_runs) and eval settings (app_settings), all jsonb. */
@Repository
public class EvalStore {

    private static final String ITEM_COLUMNS = "id, slug, source, request::text AS request, human_scores::text AS human_scores";
    private static final String RUN_COLUMNS = "r.id, r.prompt_version_id, p.version, r.model, r.status, r.triggered_by, "
            + "r.items_total, r.items_failed, r.metrics::text AS metrics, r.started_at, r.finished_at";

    private final JdbcTemplate jdbc;
    private final ObjectMapper json = new ObjectMapper()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    public EvalStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    // ------------------------------------------------------------------ golden set

    public List<EvalItem> scoredItems() {
        return jdbc.query("SELECT " + ITEM_COLUMNS + " FROM eval_items WHERE active AND human_scores IS NOT NULL ORDER BY id",
                this::mapItem);
    }

    public int[] counts() {
        return jdbc.queryForObject("SELECT count(*) FILTER (WHERE human_scores IS NOT NULL), count(*) "
                + "FROM eval_items WHERE active", (rs, i) -> new int[] {rs.getInt(1), rs.getInt(2)});
    }

    /** Next unscored item in a fixed shuffled order, so strong and weak answers are mixed. */
    public Optional<EvalItem> nextUnscored(Collection<Long> skip) {
        String exclude = skip.isEmpty() ? "" : " AND id NOT IN ("
                + skip.stream().map(String::valueOf).collect(Collectors.joining(",")) + ")";
        return jdbc.query("SELECT " + ITEM_COLUMNS + " FROM eval_items WHERE active AND human_scores IS NULL"
                + exclude + " ORDER BY md5(slug) LIMIT 1", this::mapItem).stream().findFirst();
    }

    public Optional<EvalItem> item(long id) {
        return jdbc.query("SELECT " + ITEM_COLUMNS + " FROM eval_items WHERE id = ?", this::mapItem, id)
                .stream().findFirst();
    }

    public void saveScores(long itemId, HumanScores scores, long scoredBy) {
        jdbc.update("UPDATE eval_items SET human_scores = ?::jsonb, scored_by = ?, scored_at = now() WHERE id = ?",
                write(scores), scoredBy, itemId);
    }

    /** Adds one of your real answers to the golden set; returns its id (existing id if added before). */
    public long addFromAttempt(long attemptId, GradingRequest request) {
        return jdbc.queryForObject("INSERT INTO eval_items (slug, source, attempt_id, request) "
                        + "VALUES (?, 'attempt', ?, ?::jsonb) "
                        + "ON CONFLICT (slug) DO UPDATE SET slug = EXCLUDED.slug RETURNING id",
                Long.class, "attempt-" + attemptId, attemptId, write(request));
    }

    // ------------------------------------------------------------------ settings

    public Thresholds thresholds() {
        String value = jdbc.query("SELECT value::text FROM app_settings WHERE key = 'eval.thresholds'",
                (rs, i) -> rs.getString(1)).stream().findFirst()
                .orElseThrow(() -> new IllegalStateException("app_settings has no eval.thresholds row"));
        return read(value, Thresholds.class);
    }

    // ------------------------------------------------------------------ runs

    public long startRun(long promptVersionId, String model, String triggeredBy, int itemsTotal) {
        return jdbc.queryForObject("INSERT INTO eval_runs (prompt_version_id, model, status, triggered_by, items_total) "
                + "VALUES (?, ?, 'running', ?, ?) RETURNING id", Long.class, promptVersionId, model, triggeredBy, itemsTotal);
    }

    public void finishRun(long runId, String status, int itemsFailed, Object metrics, Object failures, Object results) {
        jdbc.update("UPDATE eval_runs SET status = ?, items_failed = ?, metrics = ?::jsonb, failures = ?::jsonb, "
                        + "results = ?::jsonb, finished_at = now() WHERE id = ?",
                status, itemsFailed, write(metrics), write(failures), write(results), runId);
    }

    /** Runs left "running" by a restart can never finish. */
    public int markInterruptedRuns() {
        return jdbc.update("UPDATE eval_runs SET status = 'error', finished_at = now(), "
                + "failures = '[\"interrupted by an app restart\"]'::jsonb WHERE status = 'running'");
    }

    public Optional<EvalRun> latestRun(long promptVersionId) {
        return jdbc.query("SELECT " + RUN_COLUMNS + " FROM eval_runs r JOIN prompt_versions p ON p.id = r.prompt_version_id "
                + "WHERE r.prompt_version_id = ? ORDER BY r.id DESC LIMIT 1", EvalStore::mapRun, promptVersionId)
                .stream().findFirst();
    }

    /** Last passed run of a version, other than {@code excludeRunId}: the baseline to compare against. */
    public Optional<EvalRun> latestPassedRun(long promptVersionId, long excludeRunId) {
        return jdbc.query("SELECT " + RUN_COLUMNS + " FROM eval_runs r JOIN prompt_versions p ON p.id = r.prompt_version_id "
                        + "WHERE r.prompt_version_id = ? AND r.status = 'passed' AND r.id <> ? ORDER BY r.id DESC LIMIT 1",
                EvalStore::mapRun, promptVersionId, excludeRunId).stream().findFirst();
    }

    public List<EvalRun> recentRuns(int limit) {
        return jdbc.query("SELECT " + RUN_COLUMNS + " FROM eval_runs r JOIN prompt_versions p ON p.id = r.prompt_version_id "
                + "ORDER BY r.id DESC LIMIT ?", EvalStore::mapRun, limit);
    }

    // ------------------------------------------------------------------ mapping

    private EvalItem mapItem(ResultSet rs, int row) throws SQLException {
        String human = rs.getString("human_scores");
        return new EvalItem(rs.getLong("id"), rs.getString("slug"), rs.getString("source"),
                read(rs.getString("request"), GradingRequest.class),
                human == null ? null : read(human, HumanScores.class));
    }

    private static EvalRun mapRun(ResultSet rs, int row) throws SQLException {
        return new EvalRun(rs.getLong("id"), rs.getLong("prompt_version_id"), rs.getInt("version"),
                rs.getString("model"), rs.getString("status"), rs.getString("triggered_by"),
                rs.getInt("items_total"), rs.getInt("items_failed"), rs.getString("metrics"),
                instant(rs.getTimestamp("started_at")), instant(rs.getTimestamp("finished_at")));
    }

    private static Instant instant(Timestamp ts) {
        return ts == null ? null : ts.toInstant();
    }

    String write(Object value) {
        try {
            return value == null ? null : json.writeValueAsString(value);
        } catch (Exception e) {
            throw new IllegalStateException("Could not serialise " + value.getClass().getSimpleName(), e);
        }
    }

    <T> T read(String value, Class<T> type) {
        try {
            return json.readValue(value, type);
        } catch (Exception e) {
            throw new IllegalStateException("Bad JSON for " + type.getSimpleName() + ": " + e.getMessage(), e);
        }
    }
}
