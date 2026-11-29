package com.apcbadal.interviewer.coach;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** Coach reports (coach_reports: brief and report as jsonb) and the weekly-report opt-out. */
@Repository
public class CoachStore {

    /** A stored report, as JSON. */
    public record Stored(long id, String kind, String reportJson, Instant createdAt) {
    }

    private final JdbcTemplate jdbc;

    public CoachStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void save(long chatId, String kind, Instant from, Instant to, String model, int promptVersion,
                     String briefJson, String reportJson) {
        jdbc.update("INSERT INTO coach_reports (chat_id, kind, period_start, period_end, model, prompt_version, brief, report) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?::jsonb, ?::jsonb)",
                chatId, kind, Timestamp.from(from), Timestamp.from(to), model, promptVersion, briefJson, reportJson);
    }

    public Optional<Stored> latest(long chatId, Duration within) {
        return jdbc.query("SELECT id, kind, report::text, created_at FROM coach_reports WHERE chat_id = ? AND created_at > ? "
                        + "ORDER BY id DESC LIMIT 1",
                (rs, i) -> new Stored(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getTimestamp(4).toInstant()),
                chatId, Timestamp.from(Instant.now().minus(within))).stream().findFirst();
    }

    /** Active users who want the weekly report and answered at least {@code minAnswers} questions this week. */
    public List<Long> dueForWeeklyReport(int minAnswers, Instant since) {
        return jdbc.queryForList("SELECT p.chat_id FROM user_profiles p WHERE p.active AND p.weekly_report "
                        + "AND (SELECT count(*) FROM attempts a WHERE a.chat_id = p.chat_id AND a.created_at >= ?) >= ? "
                        + "AND NOT EXISTS (SELECT 1 FROM coach_reports r WHERE r.chat_id = p.chat_id AND r.kind = 'weekly' "
                        + "AND r.created_at >= ?) ORDER BY p.chat_id",
                Long.class, Timestamp.from(since), minAnswers, Timestamp.from(since.plus(Duration.ofDays(1))));
    }

    public void setWeeklyReport(long chatId, boolean on) {
        jdbc.update("UPDATE user_profiles SET weekly_report = ? WHERE chat_id = ?", on, chatId);
    }

    /** Part of /deleteme. */
    public void deleteByChatId(long chatId) {
        jdbc.update("DELETE FROM coach_reports WHERE chat_id = ?", chatId);
    }
}
