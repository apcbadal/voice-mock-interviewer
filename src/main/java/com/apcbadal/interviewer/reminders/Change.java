package com.apcbadal.interviewer.reminders;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;

/**
 * One change the reminder tools decided on. Tools only build these; {@link ReminderService} writes them,
 * so the model never touches the database, and an eval run simply doesn't apply them.
 * Stored as jsonb while a change waits for the user (anchor or manual, nearest allowed time).
 */
public record Change(Op op, List<DayOfWeek> days, LocalTime time, ScheduleSource source, LocalDate lastDay,
                     LocalTime quietStart, LocalTime quietEnd, String zone) {

    public enum Op { ADD, DELETE, DELETE_ALL, PAUSE, RESUME, QUIET, ZONE }

    /** Source is chosen when the change is applied: MANUAL, or ANCHOR in smart mode. */
    public static Change add(List<DayOfWeek> days, LocalTime time) {
        return new Change(Op.ADD, days, time, null, null, null, null, null);
    }

    public static Change delete(DayOfWeek day, LocalTime time, ScheduleSource source) {
        return new Change(Op.DELETE, List.of(day), time, source, null, null, null, null);
    }

    public static Change deleteAll() {
        return new Change(Op.DELETE_ALL, null, null, null, null, null, null, null);
    }

    /** days null = every day. Reminders come back the day after lastDay. */
    public static Change pause(List<DayOfWeek> days, LocalDate lastDay) {
        return new Change(Op.PAUSE, days, null, null, lastDay, null, null, null);
    }

    public static Change resume() {
        return new Change(Op.RESUME, null, null, null, null, null, null, null);
    }

    public static Change quiet(LocalTime start, LocalTime end) {
        return new Change(Op.QUIET, null, null, null, null, start, end, null);
    }

    public static Change zone(String zone) {
        return new Change(Op.ZONE, null, null, null, null, null, null, zone);
    }

    public Change withTime(LocalTime t) {
        return new Change(op, days, t, source, lastDay, quietStart, quietEnd, zone);
    }

    /** Adds and moves set times, which in smart mode need the user to pick anchor or manual. */
    public boolean schedules() {
        return op == Op.ADD;
    }
}
