package com.apcbadal.interviewer.coach;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import com.apcbadal.interviewer.coach.CoachBrief.MissedPoint;
import com.apcbadal.interviewer.coach.CoachBrief.TopicResult;
import com.apcbadal.interviewer.coach.CoachBrief.Week;
import com.apcbadal.interviewer.domain.StackItem;
import com.apcbadal.interviewer.domain.UserProfile;
import com.apcbadal.interviewer.reminders.PracticeStats;
import com.apcbadal.interviewer.reminders.ReminderSettings;
import com.apcbadal.interviewer.repo.StackItemRepository;

/** Builds the Coach's handoff from the attempts table: aggregates only, computed in SQL. */
@Component
public class CoachBriefBuilder {

    static final Duration WEEK = Duration.ofDays(7);
    private static final Duration HISTORY = Duration.ofDays(28);
    private static final int MAX_MISSED_POINTS = 30;

    private final JdbcTemplate jdbc;
    private final StackItemRepository stack;

    private final PracticeStats practice;

    public CoachBriefBuilder(JdbcTemplate jdbc, StackItemRepository stack, PracticeStats practice) {
        this.jdbc = jdbc;
        this.stack = stack;
        this.practice = practice;
    }

    public CoachBrief build(long chatId, UserProfile profile, Instant to) {
        Instant from = to.minus(WEEK);
        Instant historyFrom = from.minus(HISTORY);

        Map<String, Double> previous = new HashMap<>();
        jdbc.query("SELECT topic, avg(overall) FROM attempts WHERE chat_id = ? AND created_at >= ? AND created_at < ? "
                        + "GROUP BY topic",
                rs -> { previous.put(rs.getString(1), rs.getDouble(2)); },
                chatId, ts(historyFrom), ts(from));

        List<TopicResult> topics = jdbc.query(
                "SELECT topic, category, count(*), avg(overall), min(overall), max(overall) FROM attempts "
                        + "WHERE chat_id = ? AND created_at >= ? AND created_at < ? "
                        + "GROUP BY topic, category ORDER BY avg(overall), count(*) DESC",
                (rs, i) -> new TopicResult(rs.getString(1), rs.getString(2), rs.getInt(3),
                        round(rs.getDouble(4)), rs.getInt(5), rs.getInt(6), roundOrNull(previous.get(rs.getString(1)))),
                chatId, ts(from), ts(to));

        List<MissedPoint> missed = jdbc.query(
                "SELECT m, count(*) FROM attempts a, unnest(a.missed_points) AS m "
                        + "WHERE a.chat_id = ? AND a.created_at >= ? AND a.created_at < ? "
                        + "GROUP BY m ORDER BY count(*) DESC, m LIMIT " + MAX_MISSED_POINTS,
                (rs, i) -> new MissedPoint(rs.getString(1), rs.getInt(2)),
                chatId, ts(from), ts(to));

        List<String> stackTopics = stack.findByChatIdOrderByTierAscIdAsc(chatId).stream()
                .map(StackItem::getTopic).toList();

        return new CoachBrief(from, to,
                profile == null ? null : profile.roleEnum().label(),
                profile == null ? null : profile.getLevel(),
                stackTopics, week(chatId, from, to), week(chatId, from.minus(WEEK), from), topics, missed,
                practice(chatId, from, to));
    }

    /** Practice habits; a failure here never stops the report. */
    private CoachBrief.Practice practice(long chatId, Instant from, Instant to) {
        try {
            ReminderSettings s = practice.settings(chatId);
            var weakest = practice.weakestTopic(chatId, to);
            return new CoachBrief.Practice(practice.sessionsBetween(chatId, from, to),
                    practice.sessionsBetween(chatId, from.minus(WEEK), from),
                    practice.streakDays(chatId, s.zone(), to),
                    practice.bestTime(chatId).orElse(null),
                    weakest.map(PracticeStats.Weakest::topic).orElse(null),
                    weakest.map(PracticeStats.Weakest::average).orElse(null),
                    s.mode().name(), practice.hasReminders(chatId));
        } catch (RuntimeException e) {
            return null;
        }
    }

    private Week week(long chatId, Instant from, Instant to) {
        return jdbc.queryForObject("SELECT count(DISTINCT session_id), count(*), avg(overall), avg(filler_count), "
                        + "avg(words_per_minute) FROM attempts WHERE chat_id = ? AND created_at >= ? AND created_at < ?",
                (rs, i) -> {
                    int answers = rs.getInt(2);
                    return new Week(rs.getInt(1), answers,
                            answers == 0 ? null : round(rs.getDouble(3)),
                            answers == 0 ? null : round(rs.getDouble(4)),
                            rs.getObject(5) == null ? null : (int) Math.round(rs.getDouble(5)));
                },
                chatId, ts(from), ts(to));
    }

    private static Timestamp ts(Instant i) {
        return Timestamp.from(i);
    }

    private static double round(double v) {
        return Math.round(v * 10) / 10.0;
    }

    private static Double roundOrNull(Double v) {
        return v == null ? null : round(v);
    }
}
