package com.apcbadal.interviewer.reminders;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Cheap keyword routing for free text outside an interview: is this message about reminders? Only those
 * go to the reminder agent, so ordinary questions to the tutor never cost an extra model call.
 */
public final class ReminderIntent {

    public enum Kind { NONE, SETTINGS, SCHEDULE }

    private static final Pattern SETTINGS = Pattern.compile(
            "^(please\\s+)?((change|update|edit|open|show)\\s+(my\\s+)?)?reminders?\\s+(settings?|mode)\\s*[.!?]*$"
                    + "|^(change|update|edit|open)\\s+(my\\s+)?reminders?\\s*[.!?]*$"
                    + "|^reminders?\\s+settings?\\s+(badlo|change\\s+karo)\\s*$");

    private static final Pattern SCHEDULE = Pattern.compile(
            "\\b(remind(er|ers|ing)?|yaad\\s+dila\\w*|notif(y|ication|ications)|nudge|alarm"
                    + "|quiet\\s+hours?|time\\s?zone|timezone|do\\s+not\\s+disturb|don'?t\\s+disturb"
                    + "|(koi\\s+)?(message|msg)\\s+mat\\s+bhej\\w*)\\b");

    private ReminderIntent() {
    }

    public static Kind of(String text) {
        if (text == null || text.isBlank() || text.length() > 300) {
            return Kind.NONE;
        }
        String t = text.trim().toLowerCase(Locale.ROOT);
        if (SETTINGS.matcher(t).matches()) {
            return Kind.SETTINGS;
        }
        return SCHEDULE.matcher(t).find() ? Kind.SCHEDULE : Kind.NONE;
    }
}
