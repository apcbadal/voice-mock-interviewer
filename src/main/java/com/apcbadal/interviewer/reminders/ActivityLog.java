package com.apcbadal.interviewer.reminders;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * activity_event: what happened around practice, in every reminder mode. Smart mode learns from it.
 * Logging never breaks the caller: an interview carries on even if an insert fails.
 */
@Component
public class ActivityLog {

    private static final Logger log = LoggerFactory.getLogger(ActivityLog.class);

    /** A reminder counts as answered by anything the user does within this window. */
    public static final Duration RESPONSE_WINDOW = Duration.ofMinutes(60);

    public enum Type { REMINDER_SENT, SESSION_STARTED, SESSION_COMPLETED, SNOOZED, SKIPPED, IGNORED }

    /** A sent reminder and how the user answered it (null = not yet). */
    public record Reminder(long id, long chatId, Long scheduleId, LocalTime slotTime, DayType dayType, Instant sentAt,
                           boolean resend, Type answer, Integer minutes) {
    }

    private final JdbcTemplate jdbc;

    public ActivityLog(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public long reminderSent(long chatId, Long scheduleId, LocalTime slotTime, DayType dayType, boolean resend) {
        return jdbc.queryForObject("INSERT INTO activity_event (chat_id, type, schedule_id, slot_time, day_type, resend) "
                        + "VALUES (?, 'REMINDER_SENT', ?, ?, ?, ?) RETURNING id", Long.class,
                chatId, scheduleId, slotTime, dayType.name(), resend);
    }

    /** Links the session to a reminder sent in the last hour that nobody answered yet, if any. */
    public void sessionStarted(long chatId, long sessionId) {
        safely(() -> jdbc.update("INSERT INTO activity_event (chat_id, type, session_id, reminder_id) VALUES (?, 'SESSION_STARTED', ?, "
                        + "(SELECT r.id FROM activity_event r WHERE r.chat_id = ? AND r.type = 'REMINDER_SENT' AND r.created_at >= ? "
                        + "AND NOT EXISTS (SELECT 1 FROM activity_event x WHERE x.reminder_id = r.id) ORDER BY r.id DESC LIMIT 1))",
                chatId, sessionId, chatId, Timestamp.from(Instant.now().minus(RESPONSE_WINDOW))));
    }

    public void sessionCompleted(long chatId, long sessionId) {
        safely(() -> jdbc.update("INSERT INTO activity_event (chat_id, type, session_id) VALUES (?, 'SESSION_COMPLETED', ?)",
                chatId, sessionId));
    }

    /** SNOOZED or SKIPPED for a reminder. Returns false if it was already answered. */
    public boolean answer(long reminderId, long chatId, Type type, Integer minutes) {
        int n = jdbc.update("INSERT INTO activity_event (chat_id, type, reminder_id, minutes) SELECT ?, ?, ?, ? "
                        + "WHERE NOT EXISTS (SELECT 1 FROM activity_event x WHERE x.reminder_id = ? AND x.type <> 'SESSION_STARTED')",
                chatId, type.name(), reminderId, minutes, reminderId);
        return n > 0;
    }

    public Optional<Reminder> reminder(long id) {
        return jdbc.query(REMINDER_SELECT + " WHERE r.id = ? AND r.type = 'REMINDER_SENT'", ActivityLog::mapReminder, id)
                .stream().findFirst();
    }

    /**
     * Reminders older than the response window with no answer and no session started in that window
     * become IGNORED. Only first sends count: a snoozed resend has already been answered with SNOOZED.
     */
    public int markIgnored(Instant now) {
        return jdbc.update("INSERT INTO activity_event (chat_id, type, reminder_id) "
                        + "SELECT r.chat_id, 'IGNORED', r.id FROM activity_event r WHERE r.type = 'REMINDER_SENT' AND NOT r.resend "
                        + "AND r.created_at < ? AND r.created_at >= ? "
                        + "AND NOT EXISTS (SELECT 1 FROM activity_event x WHERE x.reminder_id = r.id) "
                        + "AND NOT EXISTS (SELECT 1 FROM activity_event s WHERE s.chat_id = r.chat_id AND s.type = 'SESSION_STARTED' "
                        + "AND s.created_at BETWEEN r.created_at AND r.created_at + interval '60 minutes')",
                Timestamp.from(now.minus(RESPONSE_WINDOW)), Timestamp.from(now.minus(Duration.ofDays(2))));
    }

    // ------------------------------------------------------------------ for the learner and the scheduler

    /** Start times (local) of completed sessions since {@code since}. */
    public List<ZonedDateTime> completedSessionStarts(long chatId, Instant since, ZoneId zone) {
        return jdbc.query("SELECT s.started_at FROM activity_event e JOIN interview_sessions s ON s.id = e.session_id "
                        + "WHERE e.chat_id = ? AND e.type = 'SESSION_COMPLETED' AND s.started_at >= ? ORDER BY s.started_at",
                (rs, i) -> rs.getTimestamp(1).toInstant().atZone(zone), chatId, Timestamp.from(since));
    }

    /** First sends since {@code since} with their answer, newest first. */
    public List<Reminder> reminders(long chatId, Instant since) {
        return jdbc.query(REMINDER_SELECT + " WHERE r.chat_id = ? AND r.type = 'REMINDER_SENT' AND NOT r.resend "
                + "AND r.created_at >= ? ORDER BY r.created_at DESC", ActivityLog::mapReminder, chatId, Timestamp.from(since));
    }

    /** When the user's history starts, for "still learning". Empty if there is none. */
    public Optional<Instant> firstActivity(long chatId) {
        return jdbc.query("SELECT min(created_at) FROM activity_event WHERE chat_id = ? AND type IN "
                        + "('SESSION_STARTED','SESSION_COMPLETED')", (rs, i) -> rs.getTimestamp(1), chatId)
                .stream().filter(t -> t != null).map(Timestamp::toInstant).findFirst();
    }

    /** True if an interview started recently is still open, so a reminder would interrupt it. */
    public boolean inInterview(long chatId, Instant now) {
        Integer n = jdbc.queryForObject("SELECT count(*) FROM interview_sessions WHERE chat_id = ? AND state <> 'FINISHED' "
                + "AND started_at >= ?", Integer.class, chatId, Timestamp.from(now.minus(Duration.ofHours(2))));
        return n != null && n > 0;
    }

    public boolean completedSince(long chatId, Instant since) {
        Integer n = jdbc.queryForObject("SELECT count(*) FROM activity_event WHERE chat_id = ? AND type = 'SESSION_COMPLETED' "
                + "AND created_at >= ?", Integer.class, chatId, Timestamp.from(since));
        return n != null && n > 0;
    }

    public int completedBetween(long chatId, Instant from, Instant to) {
        Integer n = jdbc.queryForObject("SELECT count(*) FROM activity_event WHERE chat_id = ? AND type = 'SESSION_COMPLETED' "
                + "AND created_at >= ? AND created_at < ?", Integer.class, chatId, Timestamp.from(from), Timestamp.from(to));
        return n == null ? 0 : n;
    }

    /** Completion times, newest first, for the streak. */
    public List<Instant> completions(long chatId, Instant since) {
        return jdbc.query("SELECT created_at FROM activity_event WHERE chat_id = ? AND type = 'SESSION_COMPLETED' "
                        + "AND created_at >= ? ORDER BY created_at DESC",
                (rs, i) -> rs.getTimestamp(1).toInstant(), chatId, Timestamp.from(since));
    }

    private static final String REMINDER_SELECT = "SELECT r.id, r.chat_id, r.schedule_id, r.slot_time, r.day_type, r.created_at, "
            + "r.resend, a.type, a.minutes FROM activity_event r LEFT JOIN LATERAL (SELECT x.type, x.minutes FROM activity_event x "
            + "WHERE x.reminder_id = r.id ORDER BY x.id LIMIT 1) a ON TRUE";

    private static Reminder mapReminder(java.sql.ResultSet rs, int i) throws java.sql.SQLException {
        long schedule = rs.getLong(3);
        boolean noSchedule = rs.wasNull();
        String dayType = rs.getString(5);
        String answer = rs.getString(8);
        int minutes = rs.getInt(9);
        boolean noMinutes = rs.wasNull();
        return new Reminder(rs.getLong(1), rs.getLong(2), noSchedule ? null : schedule, rs.getObject(4, LocalTime.class),
                dayType == null ? null : DayType.valueOf(dayType), rs.getTimestamp(6).toInstant(), rs.getBoolean(7),
                answer == null ? null : Type.valueOf(answer), noMinutes ? null : minutes);
    }

    private void safely(Runnable r) {
        try {
            r.run();
        } catch (Exception e) {
            log.warn("Activity log write failed: {}", e.getMessage());
        }
    }
}
