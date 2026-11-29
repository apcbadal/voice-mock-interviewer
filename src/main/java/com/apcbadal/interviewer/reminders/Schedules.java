package com.apcbadal.interviewer.reminders;

import java.util.List;

/** Which rows actually fire in each mode. */
public final class Schedules {

    private Schedules() {
    }

    /**
     * MANUAL: the user's own times. Smart modes: the applied learned times plus anchors, or, until anything
     * has been learned and applied, the manual times plus anchors. OFF: nothing.
     */
    public static List<ScheduleRow> effective(ReminderMode mode, List<ScheduleRow> rows) {
        return switch (mode) {
            case OFF -> List.of();
            case MANUAL -> rows.stream().filter(r -> r.source() == ScheduleSource.MANUAL).toList();
            case SMART_SUGGEST, SMART_AUTO -> {
                boolean learned = rows.stream().anyMatch(r -> r.source() == ScheduleSource.SMART);
                ScheduleSource base = learned ? ScheduleSource.SMART : ScheduleSource.MANUAL;
                yield rows.stream().filter(r -> r.source() == base || r.source() == ScheduleSource.ANCHOR).toList();
            }
        };
    }

    /** What the user edits by message: the effective times, or their manual ones while reminders are off. */
    public static List<ScheduleRow> editable(ReminderMode mode, List<ScheduleRow> rows) {
        return mode == ReminderMode.OFF ? effective(ReminderMode.MANUAL, rows) : effective(mode, rows);
    }

    public static List<Slot> slots(List<ScheduleRow> rows) {
        return rows.stream().map(Slot::of).toList();
    }
}
