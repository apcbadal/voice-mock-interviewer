package com.apcbadal.interviewer.reminders;

import java.time.Duration;
import java.time.LocalTime;

/**
 * No reminder is ever sent inside quiet hours. The window can wrap midnight (23:00 to 07:00); the start
 * is inside it and the end is not, so with the default a reminder at 07:00 is allowed and 23:00 is not.
 */
public record QuietHours(LocalTime start, LocalTime end) {

    public static final QuietHours DEFAULT = new QuietHours(LocalTime.of(23, 0), LocalTime.of(7, 0));

    /** Suggested times end this long before quiet hours start, e.g. 22:30 for 23:00. */
    private static final int BEFORE_MINUTES = 30;

    public boolean contains(LocalTime t) {
        if (start.equals(end)) {
            return false;
        }
        if (start.isBefore(end)) {
            return !t.isBefore(start) && t.isBefore(end);
        }
        return !t.isBefore(start) || t.isBefore(end);
    }

    /** The time itself if allowed, else whichever is closer: shortly before quiet hours start, or when they end. */
    public LocalTime nearestAllowed(LocalTime t) {
        if (!contains(t)) {
            return t;
        }
        LocalTime before = start.minusMinutes(BEFORE_MINUTES);
        if (contains(before)) { // a very short allowed window; fall back to the end
            return end;
        }
        long toBefore = circularMinutes(before, t);
        long toAfter = circularMinutes(t, end);
        return toBefore <= toAfter ? before : end;
    }

    public long lengthMinutes() {
        return circularMinutes(start, end);
    }

    /** Minutes going forward from a to b, 0..1439. */
    static long circularMinutes(LocalTime a, LocalTime b) {
        long m = Duration.between(a, b).toMinutes();
        return ((m % 1440) + 1440) % 1440;
    }

    public String label() {
        return Times.label(start) + "–" + Times.label(end);
    }
}
