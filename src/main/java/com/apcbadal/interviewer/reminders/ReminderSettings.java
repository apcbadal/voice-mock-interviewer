package com.apcbadal.interviewer.reminders;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;

/** user_reminder_settings, or the defaults for a user who never opened /reminders. */
public record ReminderSettings(long chatId, ReminderMode mode, ZoneId zone, QuietHours quiet, LocalDate skipDate,
                               Instant lastScheduleChangeAt, String pendingJson) {

    public static final ZoneId DEFAULT_ZONE = ZoneId.of("Asia/Kolkata");

    public static ReminderSettings defaults(long chatId) {
        return new ReminderSettings(chatId, ReminderMode.MANUAL, DEFAULT_ZONE, QuietHours.DEFAULT, null, null, null);
    }
}
