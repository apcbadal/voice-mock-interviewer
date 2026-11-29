package com.apcbadal.interviewer.reminders;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.LocalTime;

import org.junit.jupiter.api.Test;

class QuietHoursTest {

    private final QuietHours q = QuietHours.DEFAULT; // 23:00-07:00

    @Test
    void wrapsMidnightWithStartInsideAndEndOutside() {
        assertTrue(q.contains(LocalTime.of(23, 0)));
        assertTrue(q.contains(LocalTime.of(2, 0)));
        assertTrue(q.contains(LocalTime.of(6, 59)));
        assertFalse(q.contains(LocalTime.of(7, 0)));
        assertFalse(q.contains(LocalTime.of(22, 59)));
        assertFalse(q.contains(LocalTime.of(12, 0)));
    }

    @Test
    void sameDayWindow() {
        QuietHours day = new QuietHours(LocalTime.of(13, 0), LocalTime.of(14, 0));
        assertTrue(day.contains(LocalTime.of(13, 30)));
        assertFalse(day.contains(LocalTime.of(14, 0)));
        assertFalse(day.contains(LocalTime.of(23, 30)));
    }

    @Test
    void nearestAllowedTimeIsJustBeforeOrAtTheEnd() {
        assertEquals(LocalTime.of(22, 30), q.nearestAllowed(LocalTime.of(23, 0)));
        assertEquals(LocalTime.of(22, 30), q.nearestAllowed(LocalTime.of(23, 45)));
        assertEquals(LocalTime.of(7, 0), q.nearestAllowed(LocalTime.of(6, 30)));
        assertEquals(LocalTime.of(7, 0), q.nearestAllowed(LocalTime.of(4, 0)));
        assertEquals(LocalTime.of(21, 0), q.nearestAllowed(LocalTime.of(21, 0)));
    }

    @Test
    void quietHoursMustLeaveTimeForReminders() {
        assertTrue(ReminderTools.validateQuiet(new QuietHours(LocalTime.of(20, 0), LocalTime.of(20, 0))) != null);
        assertTrue(ReminderTools.validateQuiet(new QuietHours(LocalTime.of(18, 0), LocalTime.of(12, 0))) != null);
        assertEquals(null, ReminderTools.validateQuiet(new QuietHours(LocalTime.of(22, 0), LocalTime.of(6, 0))));
        assertEquals("11:00 pm–7:00 am", q.label());
    }
}
