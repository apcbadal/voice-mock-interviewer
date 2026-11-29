package com.apcbadal.interviewer.reminders;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;

/** One reminder_schedule row. */
public record ScheduleRow(long id, long chatId, DayOfWeek day, LocalTime time, ScheduleSource source,
                          Instant pausedUntil, Instant snoozedUntil, LocalDate lastSentOn) {

    public boolean pausedAt(Instant now) {
        return pausedUntil != null && pausedUntil.isAfter(now);
    }
}
