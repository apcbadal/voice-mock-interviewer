package com.apcbadal.interviewer.reminders;

import java.time.DayOfWeek;
import java.util.EnumSet;
import java.util.Set;

/** Weekdays and weekends are learned separately: most people practise at different times on each. */
public enum DayType {
    WEEKDAY, WEEKEND;

    public static DayType of(DayOfWeek d) {
        return d == DayOfWeek.SATURDAY || d == DayOfWeek.SUNDAY ? WEEKEND : WEEKDAY;
    }

    public Set<DayOfWeek> days() {
        return this == WEEKEND ? EnumSet.of(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY)
                : EnumSet.range(DayOfWeek.MONDAY, DayOfWeek.FRIDAY);
    }

    public String label() {
        return this == WEEKEND ? "weekends" : "weekdays";
    }
}
