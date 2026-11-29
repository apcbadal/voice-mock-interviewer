package com.apcbadal.interviewer.reminders;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;

class ScheduleFormatterTest {

    static List<Slot> slots(Set<DayOfWeek> days, int h, int m, ScheduleSource source) {
        List<Slot> out = new ArrayList<>();
        days.forEach(d -> out.add(new Slot(d, LocalTime.of(h, m), source, null)));
        return out;
    }

    @Test
    void readsLikeASentence() {
        List<Slot> s = new ArrayList<>(slots(DayType.WEEKDAY.days(), 21, 30, ScheduleSource.MANUAL));
        s.addAll(slots(EnumSet.of(DayOfWeek.SUNDAY), 10, 0, ScheduleSource.MANUAL));
        assertEquals("Mon–Fri 9:30 pm, Sun 10:00 am", ScheduleFormatter.format(s));
    }

    @Test
    void dayGroups() {
        assertEquals("Every day", ScheduleFormatter.days(EnumSet.allOf(DayOfWeek.class)));
        assertEquals("Sat, Sun", ScheduleFormatter.days(DayType.WEEKEND.days()));
        assertEquals("Mon, Wed, Fri", ScheduleFormatter.days(EnumSet.of(DayOfWeek.MONDAY, DayOfWeek.WEDNESDAY, DayOfWeek.FRIDAY)));
        assertEquals("Mon–Wed, Sat", ScheduleFormatter.days(EnumSet.of(DayOfWeek.MONDAY, DayOfWeek.TUESDAY,
                DayOfWeek.WEDNESDAY, DayOfWeek.SATURDAY)));
        assertEquals("no reminders", ScheduleFormatter.format(List.of()));
    }

    @Test
    void marksAnchorsAndPauses() {
        Instant now = Instant.parse("2026-11-25T04:30:00Z"); // Wed 10:00 IST
        Instant backMonday = Instant.parse("2026-11-29T18:30:00Z"); // Mon 30 Nov 00:00 IST
        List<Slot> s = new ArrayList<>(slots(EnumSet.of(DayOfWeek.MONDAY), 20, 0, ScheduleSource.ANCHOR));
        s.add(new Slot(DayOfWeek.SATURDAY, LocalTime.of(10, 0), ScheduleSource.MANUAL, backMonday));
        assertEquals("Mon 8:00 pm (fixed), Sat 10:00 am (paused till Sun 29 Nov)",
                ScheduleFormatter.format(s, ReminderSettings.DEFAULT_ZONE, now));
    }
}
