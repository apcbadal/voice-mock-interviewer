package com.apcbadal.interviewer.reminders;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.DayOfWeek;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;

import org.junit.jupiter.api.Test;

/** The backend checks every tool call; these are the rules the model can't get around. */
class ReminderToolsTest {

    /** Wednesday 25 Nov 2026, 10:00 India time. */
    static final ZonedDateTime NOW = LocalDateTime.parse("2026-11-25T10:00").atZone(ReminderSettings.DEFAULT_ZONE);

    static ReminderTools tools(List<Slot> current) {
        return new ReminderTools(ReminderSettings.defaults(1), NOW, current);
    }

    static List<Slot> weekdaysAt(int h, int m) {
        return new ArrayList<>(ScheduleFormatterTest.slots(DayType.WEEKDAY.days(), h, m, ScheduleSource.MANUAL));
    }

    @Test
    void setsWeekdaysAndRepeatsTheSchedule() {
        ReminderTools t = tools(List.of());
        String r = t.setReminder(List.of("WEEKDAYS"), "21:30");
        assertTrue(r.startsWith("Done"), r);
        assertEquals(1, t.changes().size());
        assertEquals(5, t.working().size());
        assertEquals(List.of("MON", "TUE", "WED", "THU", "FRI"), t.calls().get(0).args().get("days"));
        assertEquals("Added Mon–Fri 9:30 pm.", t.confirmations().get(0));
    }

    @Test
    void rejectsQuietHoursAndSuggestsTheNearestAllowedTime() {
        ReminderTools t = tools(weekdaysAt(21, 30));
        String r = t.updateReminder("FRI", null, "23:00");
        assertTrue(r.startsWith("Rejected"), r);
        assertTrue(t.stopped());
        assertTrue(t.changes().isEmpty(), "nothing is changed until the user agrees");
        assertEquals(LocalTime.of(22, 30), t.quietRejection().suggested());
        // the stored plan moves Friday to the suggested time
        List<Change> plan = t.quietRejection().changes();
        assertEquals(Change.Op.DELETE, plan.get(0).op());
        assertEquals(LocalTime.of(22, 30), plan.get(1).time());
        assertTrue(t.calls().get(0).countsForEval(), "the call itself was right");
        // the turn is over: further calls are ignored
        assertTrue(t.setReminder(List.of("SUN"), "10:00").startsWith("Stopped"));
    }

    @Test
    void movesTheOnlyReminderOfThatDay() {
        ReminderTools t = tools(weekdaysAt(21, 30));
        t.updateReminder("FRI", null, "22:00");
        assertEquals("Moved Fri 9:30 pm to 10:00 pm.", t.confirmations().get(0));
        assertTrue(t.working().stream().anyMatch(s -> s.day() == DayOfWeek.FRIDAY && s.time().equals(LocalTime.of(22, 0))));
        assertFalse(t.working().stream().anyMatch(s -> s.day() == DayOfWeek.FRIDAY && s.time().equals(LocalTime.of(21, 30))));
    }

    @Test
    void asksWhichOneWhenADayHasTwo() {
        List<Slot> current = weekdaysAt(21, 30);
        current.add(new Slot(DayOfWeek.FRIDAY, LocalTime.of(8, 0), ScheduleSource.MANUAL, null));
        ReminderTools t = tools(current);
        String r = t.updateReminder("FRI", null, "22:00");
        assertTrue(r.contains("Pass fromTime"), r);
        assertFalse(t.calls().get(0).countsForEval());
        t.updateReminder("FRI", "08:00", "09:00");
        assertEquals(1, t.confirmations().size());
    }

    @Test
    void rejectsMalformedInput() {
        ReminderTools t = tools(List.of());
        assertTrue(t.setReminder(List.of("FUNDAY"), "21:30").startsWith("Rejected"));
        assertTrue(t.setReminder(List.of("MON"), "9:30 pm").startsWith("Rejected"));
        assertTrue(t.setReminder(List.of("MON"), "25:00").startsWith("Rejected"));
        assertTrue(t.setTimezone("Mars/Olympus").startsWith("Rejected"));
        assertTrue(t.setTimezone("IST").startsWith("Rejected"));
        assertTrue(t.pauseReminders("2026-11-20", null).startsWith("Rejected"), "past date");
        assertTrue(t.pauseReminders("2027-06-01", null).startsWith("Rejected"), "too long");
        assertTrue(t.changes().isEmpty());
        assertTrue(t.calls().stream().noneMatch(ReminderTools.Call::countsForEval));
    }

    @Test
    void pausesOnlyTheWeekendAndItEndsByItself() {
        List<Slot> current = new ArrayList<>(ScheduleFormatterTest.slots(EnumSet.allOf(DayOfWeek.class), 21, 0, ScheduleSource.MANUAL));
        ReminderTools t = tools(current);
        t.pauseReminders("2026-11-29", List.of("SAT", "SUN"));
        long paused = t.working().stream().filter(s -> s.pausedUntil() != null).count();
        assertEquals(2, (int) paused);
        // back on Monday 30 Nov at 00:00 local
        assertEquals("2026-11-29T18:30:00Z", t.working().stream().filter(s -> s.pausedUntil() != null)
                .findFirst().orElseThrow().pausedUntil().toString());
        assertTrue(t.confirmations().get(0).startsWith("Sat, Sun reminders are paused until Sun 29 Nov"));
    }

    @Test
    void deletesByTimeOrEverything() {
        List<Slot> current = weekdaysAt(21, 30);
        current.add(new Slot(DayOfWeek.SUNDAY, LocalTime.of(10, 0), ScheduleSource.MANUAL, null));
        ReminderTools t = tools(current);
        t.deleteReminder(null, "21:30", null);
        assertEquals(1, t.working().size());
        assertEquals(5, t.changes().size());
        t.deleteReminder(null, null, true);
        assertTrue(t.working().isEmpty());
        assertTrue(t.deleteReminder(null, null, null).startsWith("Rejected"));
    }

    @Test
    void clarificationEndsTheTurn() {
        ReminderTools t = tools(List.of());
        t.askClarification("What time in the evening?", List.of("6 pm", "8 pm", "10 pm"));
        assertTrue(t.stopped());
        assertEquals(3, t.clarification().options().size());
        assertTrue(tools(List.of()).askClarification("When?", List.of("8 pm")).startsWith("Rejected"));
    }

    @Test
    void atMostThreePerDayAndQuietHoursWarnAboutBlockedTimes() {
        List<Slot> current = new ArrayList<>();
        for (int h : new int[] {8, 13, 20}) {
            current.add(new Slot(DayOfWeek.MONDAY, LocalTime.of(h, 0), ScheduleSource.MANUAL, null));
        }
        ReminderTools t = tools(current);
        assertTrue(t.setReminder(List.of("MON"), "21:00").contains("already has 3"));
        t.setQuietHours("19:30", "07:00");
        assertTrue(t.confirmations().get(0).contains("Mon 8:00 pm falls inside them"), t.confirmations().get(0));
    }
}
