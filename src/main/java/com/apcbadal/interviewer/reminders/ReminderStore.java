package com.apcbadal.interviewer.reminders;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/** Settings, schedule rows, learned slots and proposals. The only code that writes reminder tables. */
@Repository
public class ReminderStore {

    private static final String SETTINGS = "chat_id, mode, timezone, quiet_start, quiet_end, skip_date, "
            + "last_schedule_change_at, pending::text AS pending";
    private static final String SETTINGS_S = "s.chat_id, s.mode, s.timezone, s.quiet_start, s.quiet_end, s.skip_date, "
            + "s.last_schedule_change_at, s.pending::text AS pending";
    private static final String ROW = "id, chat_id, day_of_week, time_local, source, paused_until, snoozed_until, last_sent_on";

    private final JdbcTemplate jdbc;

    public ReminderStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    // ------------------------------------------------------------------ settings

    public ReminderSettings settings(long chatId) {
        return jdbc.query("SELECT " + SETTINGS + " FROM user_reminder_settings WHERE chat_id = ?",
                ReminderStore::mapSettings, chatId).stream().findFirst().orElse(ReminderSettings.defaults(chatId));
    }

    private void ensure(long chatId) {
        jdbc.update("INSERT INTO user_reminder_settings (chat_id) VALUES (?) ON CONFLICT (chat_id) DO NOTHING", chatId);
    }

    public void setMode(long chatId, ReminderMode mode) {
        ensure(chatId);
        jdbc.update("UPDATE user_reminder_settings SET mode = ?, updated_at = now() WHERE chat_id = ?", mode.name(), chatId);
    }

    public void setQuiet(long chatId, QuietHours q) {
        ensure(chatId);
        jdbc.update("UPDATE user_reminder_settings SET quiet_start = ?, quiet_end = ?, updated_at = now() WHERE chat_id = ?",
                q.start(), q.end(), chatId);
    }

    public void setZone(long chatId, ZoneId zone) {
        ensure(chatId);
        jdbc.update("UPDATE user_reminder_settings SET timezone = ?, updated_at = now() WHERE chat_id = ?", zone.getId(), chatId);
    }

    public void setSkipDate(long chatId, LocalDate day) {
        ensure(chatId);
        jdbc.update("UPDATE user_reminder_settings SET skip_date = ?, updated_at = now() WHERE chat_id = ?", day, chatId);
    }

    public void setPending(long chatId, String json) {
        ensure(chatId);
        jdbc.update("UPDATE user_reminder_settings SET pending = ?::jsonb, updated_at = now() WHERE chat_id = ?", json, chatId);
    }

    public void markScheduleChanged(long chatId, Instant at) {
        ensure(chatId);
        jdbc.update("UPDATE user_reminder_settings SET last_schedule_change_at = ? WHERE chat_id = ?", Timestamp.from(at), chatId);
    }

    /** Users the minute job looks at: reminders not off, bot not blocked. */
    public List<ReminderSettings> activeUsers() {
        return jdbc.query("SELECT " + SETTINGS_S + " FROM user_reminder_settings s "
                + "JOIN user_profiles p ON p.chat_id = s.chat_id WHERE p.active AND s.mode <> 'OFF'", ReminderStore::mapSettings);
    }

    /** Everyone with settings, for nightly learning (learning runs in every mode). */
    public List<ReminderSettings> allUsers() {
        return jdbc.query("SELECT " + SETTINGS_S + " FROM user_reminder_settings s "
                + "JOIN user_profiles p ON p.chat_id = s.chat_id WHERE p.active", ReminderStore::mapSettings);
    }

    /** Users with recent practice but no settings row yet: they still get learned slots for later. */
    public List<Long> practisedWithoutSettings(Instant since) {
        return jdbc.query("SELECT DISTINCT e.chat_id FROM activity_event e JOIN user_profiles p ON p.chat_id = e.chat_id "
                        + "WHERE p.active AND e.created_at >= ? AND NOT EXISTS "
                        + "(SELECT 1 FROM user_reminder_settings s WHERE s.chat_id = e.chat_id)",
                (rs, i) -> rs.getLong(1), Timestamp.from(since));
    }

    // ------------------------------------------------------------------ schedule

    public List<ScheduleRow> rows(long chatId) {
        return jdbc.query("SELECT " + ROW + " FROM reminder_schedule WHERE chat_id = ? AND active "
                + "ORDER BY day_of_week, time_local", ReminderStore::mapRow, chatId);
    }

    public Optional<ScheduleRow> row(long id) {
        return jdbc.query("SELECT " + ROW + " FROM reminder_schedule WHERE id = ?", ReminderStore::mapRow, id)
                .stream().findFirst();
    }

    public void addRow(long chatId, DayOfWeek day, LocalTime time, ScheduleSource source) {
        ensure(chatId);
        jdbc.update("INSERT INTO reminder_schedule (chat_id, day_of_week, time_local, source) VALUES (?, ?, ?, ?) "
                + "ON CONFLICT (chat_id, day_of_week, time_local, source) DO UPDATE SET active = TRUE, paused_until = NULL",
                chatId, day.getValue(), time, source.name());
    }

    public void deleteRow(long chatId, DayOfWeek day, LocalTime time, ScheduleSource source) {
        jdbc.update("DELETE FROM reminder_schedule WHERE chat_id = ? AND day_of_week = ? AND time_local = ? AND source = ?",
                chatId, day.getValue(), time, source.name());
    }

    public void deleteAllRows(long chatId) {
        jdbc.update("DELETE FROM reminder_schedule WHERE chat_id = ?", chatId);
    }

    /** Replaces the applied learned schedule. MANUAL and ANCHOR rows are never touched. */
    @Transactional
    public void replaceSmart(long chatId, Collection<Slot> slots) {
        ensure(chatId);
        jdbc.update("DELETE FROM reminder_schedule WHERE chat_id = ? AND source = 'SMART'", chatId);
        for (Slot s : slots) {
            addRow(chatId, s.day(), s.time(), ScheduleSource.SMART);
        }
    }

    /** days null = all of them. */
    public void pause(long chatId, Collection<DayOfWeek> days, Instant until) {
        if (days == null) {
            jdbc.update("UPDATE reminder_schedule SET paused_until = ? WHERE chat_id = ?", Timestamp.from(until), chatId);
            return;
        }
        for (DayOfWeek d : days) {
            jdbc.update("UPDATE reminder_schedule SET paused_until = ? WHERE chat_id = ? AND day_of_week = ?",
                    Timestamp.from(until), chatId, d.getValue());
        }
    }

    public void resume(long chatId) {
        jdbc.update("UPDATE reminder_schedule SET paused_until = NULL WHERE chat_id = ?", chatId);
    }

    /** Housekeeping: pauses that have ended. Behaviour doesn't depend on it, the read checks the time. */
    public int clearEndedPauses(Instant now) {
        return jdbc.update("UPDATE reminder_schedule SET paused_until = NULL WHERE paused_until <= ?", Timestamp.from(now));
    }

    /** Marks the rows as done for today so each slot fires at most once a day. */
    public void markSent(Collection<Long> rowIds, LocalDate localDate) {
        for (long id : rowIds) {
            jdbc.update("UPDATE reminder_schedule SET last_sent_on = ? WHERE id = ?", localDate, id);
        }
    }

    public void snooze(long rowId, Instant until) {
        jdbc.update("UPDATE reminder_schedule SET snoozed_until = ? WHERE id = ?", until == null ? null : Timestamp.from(until), rowId);
    }

    // ------------------------------------------------------------------ learned slots

    @Transactional
    public void saveLearned(long chatId, List<SlotLearner.LearnedSlot> slots) {
        jdbc.update("DELETE FROM learned_slot WHERE chat_id = ?", chatId);
        for (SlotLearner.LearnedSlot s : slots) {
            jdbc.update("INSERT INTO learned_slot (chat_id, day_type, rank, time_local, sessions, score, weak, reason) "
                            + "VALUES (?, ?, ?, ?, ?, ?, ?, ?)", chatId, s.dayType().name(), s.rank(), s.time(),
                    s.sessions(), s.score(), s.weak(), s.reason());
        }
    }

    public List<SlotLearner.LearnedSlot> learned(long chatId) {
        return jdbc.query("SELECT day_type, rank, time_local, sessions, score, weak, reason FROM learned_slot "
                        + "WHERE chat_id = ? ORDER BY day_type, rank",
                (rs, i) -> new SlotLearner.LearnedSlot(DayType.valueOf(rs.getString(1)), rs.getInt(2), rs.getObject(3, LocalTime.class),
                        rs.getInt(4), rs.getDouble(5), rs.getBoolean(6), rs.getString(7)), chatId);
    }

    // ------------------------------------------------------------------ proposals

    public record Proposal(long id, long chatId, ReminderMode mode, String status, String previousJson,
                           String proposedJson, String reason, Instant createdAt, Instant undoUntil) {
    }

    private static final String PROPOSAL = "id, chat_id, mode, status, previous::text, proposed::text, reason, created_at, undo_until";

    public long addProposal(long chatId, ReminderMode mode, String previousJson, String proposedJson, String reason) {
        return jdbc.queryForObject("INSERT INTO reminder_proposals (chat_id, mode, status, previous, proposed, reason) "
                        + "VALUES (?, ?, 'new', ?::jsonb, ?::jsonb, ?) RETURNING id", Long.class,
                chatId, mode.name(), previousJson, proposedJson, reason);
    }

    public Optional<Proposal> proposal(long id) {
        return jdbc.query("SELECT " + PROPOSAL + " FROM reminder_proposals WHERE id = ?", ReminderStore::mapProposal, id)
                .stream().findFirst();
    }

    /** Created but not yet shown; the minute job sends them outside quiet hours. */
    public List<Proposal> undelivered() {
        return jdbc.query("SELECT " + PROPOSAL + " FROM reminder_proposals WHERE status = 'new' ORDER BY id",
                ReminderStore::mapProposal);
    }

    /** At most one schedule proposal per user per week, whatever its outcome. */
    public boolean proposedSince(long chatId, Instant since) {
        Integer n = jdbc.queryForObject("SELECT count(*) FROM reminder_proposals WHERE chat_id = ? AND created_at >= ?",
                Integer.class, chatId, Timestamp.from(since));
        return n != null && n > 0;
    }

    /** The same schedule was kept or undone recently: don't offer it again. */
    public boolean turnedDown(long chatId, String proposedJson, Instant since) {
        Integer n = jdbc.queryForObject("SELECT count(*) FROM reminder_proposals WHERE chat_id = ? AND proposed = ?::jsonb "
                        + "AND status IN ('kept', 'undone') AND created_at >= ?", Integer.class,
                chatId, proposedJson, Timestamp.from(since));
        return n != null && n > 0;
    }

    public void setProposalStatus(long id, String status, Instant undoUntil) {
        jdbc.update("UPDATE reminder_proposals SET status = ?, undo_until = ?, decided_at = CASE WHEN ? IN "
                        + "('accepted','kept','other','undone','expired') THEN now() ELSE decided_at END, "
                        + "sent_at = CASE WHEN ? IN ('pending','applied') THEN now() ELSE sent_at END WHERE id = ?",
                status, undoUntil == null ? null : Timestamp.from(undoUntil), status, status, id);
    }

    /** Suggestions nobody answered in a week, and expired undo windows. */
    public int expireProposals(Instant now) {
        return jdbc.update("UPDATE reminder_proposals SET status = 'expired', decided_at = now() "
                + "WHERE status = 'pending' AND sent_at < ?", Timestamp.from(now.minusSeconds(7 * 86400)));
    }

    // ------------------------------------------------------------------ /deleteme

    @Transactional
    public void deleteByChatId(long chatId) {
        jdbc.update("DELETE FROM reminder_proposals WHERE chat_id = ?", chatId);
        jdbc.update("DELETE FROM learned_slot WHERE chat_id = ?", chatId);
        jdbc.update("DELETE FROM activity_event WHERE chat_id = ?", chatId);
        jdbc.update("DELETE FROM reminder_schedule WHERE chat_id = ?", chatId);
        jdbc.update("DELETE FROM user_reminder_settings WHERE chat_id = ?", chatId);
    }

    // ------------------------------------------------------------------ mapping

    private static ReminderSettings mapSettings(ResultSet rs, int i) throws SQLException {
        ZoneId zone;
        try {
            zone = ZoneId.of(rs.getString("timezone"));
        } catch (Exception e) {
            zone = ReminderSettings.DEFAULT_ZONE;
        }
        Timestamp changed = rs.getTimestamp("last_schedule_change_at");
        return new ReminderSettings(rs.getLong("chat_id"),
                ReminderMode.parse(rs.getString("mode")).orElse(ReminderMode.MANUAL), zone,
                new QuietHours(rs.getObject("quiet_start", LocalTime.class), rs.getObject("quiet_end", LocalTime.class)),
                rs.getObject("skip_date", LocalDate.class), changed == null ? null : changed.toInstant(),
                rs.getString("pending"));
    }

    private static ScheduleRow mapRow(ResultSet rs, int i) throws SQLException {
        Timestamp paused = rs.getTimestamp("paused_until");
        Timestamp snoozed = rs.getTimestamp("snoozed_until");
        return new ScheduleRow(rs.getLong("id"), rs.getLong("chat_id"), DayOfWeek.of(rs.getInt("day_of_week")),
                rs.getObject("time_local", LocalTime.class), ScheduleSource.valueOf(rs.getString("source")),
                paused == null ? null : paused.toInstant(), snoozed == null ? null : snoozed.toInstant(),
                rs.getObject("last_sent_on", LocalDate.class));
    }

    private static Proposal mapProposal(ResultSet rs, int i) throws SQLException {
        Timestamp undo = rs.getTimestamp(9);
        return new Proposal(rs.getLong(1), rs.getLong(2), ReminderMode.parse(rs.getString(3)).orElse(ReminderMode.SMART_SUGGEST),
                rs.getString(4), rs.getString(5), rs.getString(6), rs.getString(7), rs.getTimestamp(8).toInstant(),
                undo == null ? null : undo.toInstant());
    }
}
