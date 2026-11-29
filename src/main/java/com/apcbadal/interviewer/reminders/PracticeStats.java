package com.apcbadal.interviewer.reminders;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Practice numbers for reminder texts and the weekly insight. All SQL and Java, so whatever the Coach
 * or a reminder says about sessions, streaks or best times comes from here and not from a model.
 */
@Component
public class PracticeStats {

    public record Weakest(String topic, double average, int answers) {
    }

    private final JdbcTemplate jdbc;
    private final ActivityLog activity;
    private final ReminderStore store;

    public PracticeStats(JdbcTemplate jdbc, ActivityLog activity, ReminderStore store) {
        this.jdbc = jdbc;
        this.activity = activity;
        this.store = store;
    }

    /** Lowest average over the last 4 weeks among topics with at least 2 answers. */
    public Optional<Weakest> weakestTopic(long chatId, Instant now) {
        return jdbc.query("SELECT topic, avg(overall), count(*) FROM attempts WHERE chat_id = ? AND created_at >= ? "
                        + "GROUP BY topic HAVING count(*) >= 2 ORDER BY avg(overall) ASC, count(*) DESC, topic LIMIT 1",
                (rs, i) -> new Weakest(rs.getString(1), Math.round(rs.getDouble(2) * 10) / 10.0, rs.getInt(3)),
                chatId, Timestamp.from(now.minus(Duration.ofDays(28)))).stream().findFirst();
    }

    /** Days in a row with a completed session, ending today (or yesterday, if today has none yet). */
    public int streakDays(long chatId, ZoneId zone, Instant now) {
        Set<LocalDate> days = new TreeSet<>();
        activity.completions(chatId, now.minus(Duration.ofDays(120))).forEach(t -> days.add(t.atZone(zone).toLocalDate()));
        return streak(days, now.atZone(zone).toLocalDate());
    }

    static int streak(Set<LocalDate> days, LocalDate today) {
        LocalDate d = days.contains(today) ? today : today.minusDays(1);
        int n = 0;
        while (days.contains(d)) {
            n++;
            d = d.minusDays(1);
        }
        return n;
    }

    public int sessionsBetween(long chatId, Instant from, Instant to) {
        return activity.completedBetween(chatId, from, to);
    }

    /** "weekdays around 9:15 pm and weekends around 10:30 am", from the learned slots; empty if none. */
    public Optional<String> bestTime(long chatId) {
        List<String> parts = new ArrayList<>();
        for (DayType type : DayType.values()) {
            store.learned(chatId).stream()
                    .filter(l -> l.dayType() == type && !l.weak())
                    .findFirst()
                    .ifPresent(l -> parts.add(type.label() + " around " + Times.label(l.time())));
        }
        return parts.isEmpty() ? Optional.empty() : Optional.of(String.join(" and ", parts));
    }

    /** The best weekend slot, when the weekly insight goes out. */
    public Optional<java.time.LocalTime> bestWeekendTime(long chatId) {
        return store.learned(chatId).stream()
                .filter(l -> l.dayType() == DayType.WEEKEND && !l.weak())
                .map(SlotLearner.LearnedSlot::time)
                .findFirst();
    }

    public ReminderSettings settings(long chatId) {
        return store.settings(chatId);
    }

    public boolean hasReminders(long chatId) {
        return !store.rows(chatId).isEmpty();
    }
}
