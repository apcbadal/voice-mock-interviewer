package com.apcbadal.interviewer.reminders;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.Test;

/** Synthetic users: consistent, shifting, ignoring, snoozing, sparse, night owl. */
class SlotLearnerTest {

    static final LocalDate TODAY = LocalDate.of(2026, 11, 29); // Sunday

    /** One session at h:m on every weekday (or weekend day) between daysAgoFrom and daysAgoTo. */
    static List<ZonedDateTime> sessions(DayType type, int daysAgoFrom, int daysAgoTo, int h, int m) {
        List<ZonedDateTime> out = new ArrayList<>();
        for (int ago = daysAgoFrom; ago >= daysAgoTo; ago--) {
            LocalDate d = TODAY.minusDays(ago);
            if (DayType.of(d.getDayOfWeek()) == type) {
                out.add(d.atTime(h, m).atZone(ReminderSettings.DEFAULT_ZONE));
            }
        }
        return out;
    }

    static List<SlotLearner.LearnedSlot> learn(List<ZonedDateTime> s, List<SlotLearner.ReminderResult> r) {
        return SlotLearner.learn(s, r, TODAY, QuietHours.DEFAULT);
    }

    static Optional<SlotLearner.LearnedSlot> best(List<SlotLearner.LearnedSlot> slots, DayType type) {
        return slots.stream().filter(l -> l.dayType() == type && l.rank() == 1).findFirst();
    }

    static List<SlotLearner.ReminderResult> results(DayType type, LocalTime slot, SlotLearner.Outcome o, Integer minutes, int n) {
        List<SlotLearner.ReminderResult> out = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            out.add(new SlotLearner.ReminderResult(type, slot, Instant.parse("2026-11-20T15:00:00Z").plusSeconds(86400L * i), o, minutes));
        }
        return out;
    }

    @Test
    void consistentUserGetsASlotJustBeforeTheirUsualTime() {
        List<ZonedDateTime> s = sessions(DayType.WEEKDAY, 27, 0, 21, 35);
        List<SlotLearner.LearnedSlot> slots = learn(s, List.of());
        SlotLearner.LearnedSlot w = best(slots, DayType.WEEKDAY).orElseThrow();
        assertEquals(LocalTime.of(21, 15), w.time()); // 21:35 - 10 min, down to the quarter hour
        assertEquals(20, w.sessions());
        assertFalse(w.weak());
        assertTrue(best(slots, DayType.WEEKEND).isEmpty(), "no weekend practice, no weekend slot");
    }

    @Test
    void shiftingUserFollowsTheRecentHabit() {
        List<ZonedDateTime> s = new ArrayList<>(sessions(DayType.WEEKDAY, 27, 15, 19, 30)); // old habit, more sessions
        s.addAll(sessions(DayType.WEEKDAY, 7, 0, 22, 10)); // new habit, fewer but recent
        List<SlotLearner.LearnedSlot> slots = learn(s, List.of());
        assertEquals(LocalTime.of(22, 0), best(slots, DayType.WEEKDAY).orElseThrow().time());
        SlotLearner.LearnedSlot second = slots.stream().filter(l -> l.dayType() == DayType.WEEKDAY && l.rank() == 2).findFirst().orElseThrow();
        assertEquals(LocalTime.of(19, 15), second.time());
    }

    @Test
    void ignoringUserGetsTheSlotMarkedWeakAndThePlannerUsesTheNextOne() {
        List<ZonedDateTime> s = new ArrayList<>(sessions(DayType.WEEKDAY, 20, 0, 21, 35));
        s.addAll(sessions(DayType.WEEKDAY, 20, 6, 8, 20));
        List<SlotLearner.ReminderResult> ignored = results(DayType.WEEKDAY, LocalTime.of(21, 15), SlotLearner.Outcome.IGNORED, null, 3);
        List<SlotLearner.LearnedSlot> slots = learn(s, ignored);
        SlotLearner.LearnedSlot first = best(slots, DayType.WEEKDAY).orElseThrow();
        assertTrue(first.weak(), first.reason());
        assertTrue(first.reason().contains("ignored 3 times"));

        Optional<SmartPlanner.Plan> plan = SmartPlanner.plan(slots,
                ScheduleFormatterTest.slots(DayType.WEEKDAY.days(), 21, 15, ScheduleSource.SMART), List.of());
        assertTrue(plan.isPresent());
        assertTrue(plan.get().proposed().stream().allMatch(p -> p.time().equals(LocalTime.of(8, 0))), plan.get().proposed().toString());
    }

    @Test
    void twoIgnoresAndAStartAreNotWeak() {
        List<ZonedDateTime> s = sessions(DayType.WEEKDAY, 20, 0, 21, 35);
        List<SlotLearner.ReminderResult> r = new ArrayList<>(results(DayType.WEEKDAY, LocalTime.of(21, 15), SlotLearner.Outcome.IGNORED, null, 2));
        r.add(new SlotLearner.ReminderResult(DayType.WEEKDAY, LocalTime.of(21, 15), Instant.parse("2026-11-27T15:45:00Z"),
                SlotLearner.Outcome.STARTED, null));
        assertFalse(best(learn(s, r), DayType.WEEKDAY).orElseThrow().weak());
    }

    @Test
    void consistentSnoozeMovesTheSlotByThatAmount() {
        List<ZonedDateTime> s = sessions(DayType.WEEKEND, 27, 0, 10, 40);
        List<SlotLearner.ReminderResult> snoozed = results(DayType.WEEKEND, LocalTime.of(10, 30), SlotLearner.Outcome.SNOOZED, 30, 3);
        SlotLearner.LearnedSlot w = best(learn(s, snoozed), DayType.WEEKEND).orElseThrow();
        assertEquals(LocalTime.of(11, 0), w.time());
        assertTrue(w.reason().contains("snooze"));
    }

    @Test
    void sparseUserHasNothingToLearn() {
        List<ZonedDateTime> s = new ArrayList<>(sessions(DayType.WEEKDAY, 6, 5, 21, 0)); // 2 sessions
        s.add(TODAY.minusDays(40).atTime(21, 0).atZone(ReminderSettings.DEFAULT_ZONE)); // outside 28 days
        assertTrue(learn(s, List.of()).isEmpty());
        assertTrue(SmartPlanner.plan(List.of(), List.of(), List.of()).isEmpty());
    }

    @Test
    void nightOwlSlotIsMovedOutOfQuietHours() {
        List<ZonedDateTime> s = sessions(DayType.WEEKDAY, 27, 0, 23, 40);
        SlotLearner.LearnedSlot w = best(learn(s, List.of()), DayType.WEEKDAY).orElseThrow();
        assertEquals(LocalTime.of(22, 30), w.time());
        assertFalse(QuietHours.DEFAULT.contains(w.time()));
    }

    @Test
    void plannerKeepsAnchorsAndSkipsLearnedTimesNearThem() {
        List<SlotLearner.LearnedSlot> learned = List.of(
                new SlotLearner.LearnedSlot(DayType.WEEKDAY, 1, LocalTime.of(21, 15), 10, 5.0, false, "10 sessions"));
        List<Slot> anchors = List.of(new Slot(DayOfWeek.MONDAY, LocalTime.of(21, 0), ScheduleSource.ANCHOR, null));
        List<Slot> manual = new ArrayList<>(ScheduleFormatterTest.slots(DayType.WEEKDAY.days(), 19, 0, ScheduleSource.MANUAL));
        manual.add(new Slot(DayOfWeek.SUNDAY, LocalTime.of(10, 0), ScheduleSource.MANUAL, null));
        SmartPlanner.Plan plan = SmartPlanner.plan(learned, manual, anchors).orElseThrow();
        assertFalse(plan.proposed().stream().anyMatch(p -> p.day() == DayOfWeek.MONDAY), "Monday has an anchor at 9 pm");
        assertEquals(4, (int) plan.proposed().stream().filter(p -> p.time().equals(LocalTime.of(21, 15))).count());
        assertTrue(plan.proposed().stream().anyMatch(p -> p.day() == DayOfWeek.SUNDAY && p.time().equals(LocalTime.of(10, 0))),
                "nothing learned for weekends, so Sunday keeps its time");
    }

    @Test
    void noProposalWhenNothingChanges() {
        List<SlotLearner.LearnedSlot> learned = List.of(
                new SlotLearner.LearnedSlot(DayType.WEEKDAY, 1, LocalTime.of(21, 15), 10, 5.0, false, "10 sessions"));
        List<Slot> current = ScheduleFormatterTest.slots(DayType.WEEKDAY.days(), 21, 15, ScheduleSource.SMART);
        assertTrue(SmartPlanner.plan(learned, current, List.of()).isEmpty());
    }
}
