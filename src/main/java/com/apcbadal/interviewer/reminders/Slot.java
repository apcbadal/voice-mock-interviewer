package com.apcbadal.interviewer.reminders;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalTime;

/** A reminder time as the tools and the formatter see it. */
public record Slot(DayOfWeek day, LocalTime time, ScheduleSource source, Instant pausedUntil) {

    public static Slot of(ScheduleRow r) {
        return new Slot(r.day(), r.time(), r.source(), r.pausedUntil());
    }

    public Slot withPausedUntil(Instant until) {
        return new Slot(day, time, source, until);
    }
}
