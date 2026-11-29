package com.apcbadal.interviewer.reminders;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.junit.jupiter.api.Test;

/** Intent routing, typed settings, the eval matcher, the scheduler's due window and streaks. */
class ReminderRoutingTest {

    @Test
    void reminderMessagesAreRoutedAndOrdinaryQuestionsAreNot() {
        for (String s : List.of("Remind me weekdays at 9:30 pm", "Move my Friday reminder to 11 pm",
                "No reminders this weekend", "Show my reminders", "Delete all reminders",
                "har weekday raat 9:30 baje yaad dilana", "shaam ko yaad dila dena", "Set my quiet hours to 10 pm",
                "change my time zone to London", "raat 10 se subah 6 tak koi message mat bhejna")) {
            assertEquals(ReminderIntent.Kind.SCHEDULE, ReminderIntent.of(s), s);
        }
        for (String s : List.of("change my reminder settings", "Reminder settings", "open reminders", "update my reminder mode")) {
            assertEquals(ReminderIntent.Kind.SETTINGS, ReminderIntent.of(s), s);
        }
        for (String s : List.of("What is Kafka?", "How do Kafka consumers get notified of rebalances?",
                "Explain the CAP theorem", "hi", "9:30")) {
            assertEquals(ReminderIntent.Kind.NONE, ReminderIntent.of(s), s);
        }
    }

    @Test
    void typedQuietHoursAndZones() {
        assertEquals(new QuietHours(LocalTime.of(23, 0), LocalTime.of(7, 0)), ReminderService.parseQuiet("23:00-07:00").orElseThrow());
        assertEquals(new QuietHours(LocalTime.of(22, 30), LocalTime.of(6, 0)), ReminderService.parseQuiet("10:30 pm to 6 am").orElseThrow());
        assertEquals(new QuietHours(LocalTime.of(0, 0), LocalTime.of(8, 0)), ReminderService.parseQuiet("12am – 8am").orElseThrow());
        assertTrue(ReminderService.parseQuiet("late night").isEmpty());
        assertTrue(ReminderService.looseTime("13 pm").isEmpty());
        assertEquals(ZoneId.of("Europe/London"), ReminderService.findZone("london").orElseThrow());
        assertEquals(ZoneId.of("America/New_York"), ReminderService.findZone("New York").orElseThrow());
        assertEquals(ZoneId.of("Asia/Kolkata"), ReminderService.findZone("Mumbai").orElseThrow());
        assertEquals(ZoneId.of("Asia/Tokyo"), ReminderService.findZone("Asia/Tokyo").orElseThrow());
        assertTrue(ReminderService.findZone("Atlantis").isEmpty());
    }

    @Test
    void evalMatcherComparesOnlyExpectedKeys() {
        Map<String, Object> want = Map.of("tool", "set_reminder", "days", List.of("FRI", "MON"), "time", "21:30");
        Map<String, Object> got = Map.of("tool", "set_reminder", "days", List.of("MON", "FRI"), "time", "21:30");
        assertTrue(ReminderEvalService.matches(List.of(want), List.of(got)));
        assertTrue(!ReminderEvalService.matches(List.of(want), List.of(Map.of("tool", "set_reminder", "days", List.of("MON"), "time", "21:30"))));
        // two calls in any order
        Map<String, Object> sun = Map.of("tool", "set_reminder", "days", List.of("SUN"), "time", "10:00");
        assertTrue(ReminderEvalService.matches(List.of(want, sun), List.of(sun, got)));
        assertTrue(!ReminderEvalService.matches(List.of(want, sun), List.of(got)));
        // any-of for dates, a scalar day against a list
        Map<String, Object> pause = Map.of("tool", "pause_reminders", "lastDay", List.of("2026-12-01", "2026-12-02"));
        assertTrue(ReminderEvalService.matches(List.of(pause), List.of(Map.of("tool", "pause_reminders", "lastDay", "2026-12-02"))));
        assertTrue(ReminderEvalService.matches(List.of(Map.of("tool", "update_reminder", "day", "FRI", "toTime", "23:00")),
                List.of(Map.of("tool", "update_reminder", "day", List.of("FRI"), "toTime", "23:00"))));
        // an extra list next to an action is fine, an extra action is not, nothing expected means nothing called
        assertTrue(ReminderEvalService.matches(List.of(want), List.of(got, Map.of("tool", "list_reminders"))));
        assertTrue(!ReminderEvalService.matches(List.of(want), List.of(got, sun)));
        assertTrue(ReminderEvalService.matches(List.of(), List.of()));
        assertTrue(!ReminderEvalService.matches(List.of(), List.of(Map.of("tool", "list_reminders"))));
        assertTrue(ReminderEvalService.matches(List.of(Map.of("tool", "delete_reminder", "all", true)),
                List.of(Map.of("tool", "delete_reminder", "all", true))));
    }

    @Test
    void slotIsDueOnceInItsWindow() {
        ScheduleRow fri = new ScheduleRow(1, 7, DayOfWeek.FRIDAY, LocalTime.of(21, 30), ScheduleSource.MANUAL, null, null, null);
        ZonedDateTime at = LocalDateTime.parse("2026-11-27T21:31").atZone(ReminderSettings.DEFAULT_ZONE);
        Instant now = at.toInstant();
        assertEquals(1, ReminderScheduler.due(List.of(fri), at, now).size());
        assertEquals(0, ReminderScheduler.due(List.of(fri), at.minusMinutes(2), now).size(), "not yet");
        assertEquals(0, ReminderScheduler.due(List.of(fri), at.plusMinutes(20), now).size(), "window passed");
        ScheduleRow sent = new ScheduleRow(1, 7, DayOfWeek.FRIDAY, LocalTime.of(21, 30), ScheduleSource.MANUAL, null, null,
                LocalDate.of(2026, 11, 27));
        assertEquals(0, ReminderScheduler.due(List.of(sent), at, now).size(), "already sent today");
        ScheduleRow paused = new ScheduleRow(1, 7, DayOfWeek.FRIDAY, LocalTime.of(21, 30), ScheduleSource.MANUAL,
                now.plusSeconds(3600), null, null);
        assertEquals(0, ReminderScheduler.due(List.of(paused), at, now).size(), "paused");
        assertEquals(0, ReminderScheduler.due(List.of(fri), at.plusDays(1), now).size(), "Saturday");
    }

    @Test
    void effectiveScheduleByMode() {
        ScheduleRow manual = new ScheduleRow(1, 7, DayOfWeek.MONDAY, LocalTime.of(20, 0), ScheduleSource.MANUAL, null, null, null);
        ScheduleRow anchor = new ScheduleRow(2, 7, DayOfWeek.TUESDAY, LocalTime.of(8, 0), ScheduleSource.ANCHOR, null, null, null);
        ScheduleRow smart = new ScheduleRow(3, 7, DayOfWeek.MONDAY, LocalTime.of(21, 15), ScheduleSource.SMART, null, null, null);
        assertEquals(List.of(manual), Schedules.effective(ReminderMode.MANUAL, List.of(manual, anchor, smart)));
        assertEquals(List.of(anchor, smart), Schedules.effective(ReminderMode.SMART_AUTO, List.of(manual, anchor, smart)));
        assertEquals(List.of(manual, anchor), Schedules.effective(ReminderMode.SMART_SUGGEST, List.of(manual, anchor)),
                "nothing learned yet: manual times plus anchors");
        assertTrue(Schedules.effective(ReminderMode.OFF, List.of(manual)).isEmpty());
        assertEquals(List.of(manual), Schedules.editable(ReminderMode.OFF, List.of(manual, smart)));
    }

    @Test
    void streakCountsBackFromTodayOrYesterday() {
        LocalDate today = LocalDate.of(2026, 11, 29);
        assertEquals(3, PracticeStats.streak(Set.of(today, today.minusDays(1), today.minusDays(2), today.minusDays(5)), today));
        assertEquals(2, PracticeStats.streak(Set.of(today.minusDays(1), today.minusDays(2)), today));
        assertEquals(0, PracticeStats.streak(Set.of(today.minusDays(3)), today));
    }

    @Test
    void daysAndTimesParseStrictly() {
        assertEquals(Optional.of(LocalTime.of(21, 30)), Times.parse("21:30"));
        assertEquals(Optional.of(LocalTime.of(7, 0)), Times.parse("7:00"));
        assertTrue(Times.parse("9:30 pm").isEmpty());
        assertEquals(Set.of(DayOfWeek.THURSDAY), Times.parseDay("Thursday").orElseThrow());
        assertEquals(DayType.WEEKEND.days(), Times.parseDay("weekends").orElseThrow());
        assertEquals(7, Times.parseDay("DAILY").orElseThrow().size());
        assertTrue(Times.parseDay("T").isEmpty());
        assertEquals("9:30 pm", Times.label(LocalTime.of(21, 30)));
    }
}
