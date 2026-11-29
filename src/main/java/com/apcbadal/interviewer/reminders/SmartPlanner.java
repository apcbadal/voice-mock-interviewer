package com.apcbadal.interviewer.reminders;

import java.time.DayOfWeek;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Turns learned slots into a proposed schedule. Each day type uses its best slot that isn't weak; a day
 * type with nothing learned keeps today's times. Anchors are never removed, and a learned time within an
 * hour of an anchor on the same day is dropped so the user doesn't get two reminders.
 */
public final class SmartPlanner {

    static final int ANCHOR_GAP_MINUTES = 60;

    /** proposed holds SMART slots only; anchors stay as they are. */
    public record Plan(List<Slot> proposed, String reason) {
    }

    private SmartPlanner() {
    }

    /**
     * @param current what fires today, excluding anchors (SMART rows, or MANUAL ones while nothing was applied)
     * @return empty when nothing was learned or the result equals today's schedule
     */
    public static Optional<Plan> plan(List<SlotLearner.LearnedSlot> learned, List<Slot> current, List<Slot> anchors) {
        List<Slot> proposed = new ArrayList<>();
        List<String> reasons = new ArrayList<>();
        boolean learnedAny = false;
        for (DayType type : DayType.values()) {
            List<SlotLearner.LearnedSlot> mine = learned.stream().filter(l -> l.dayType() == type).toList();
            Optional<SlotLearner.LearnedSlot> best = mine.stream().filter(l -> !l.weak()).findFirst();
            mine.stream().filter(SlotLearner.LearnedSlot::weak).findFirst()
                    .filter(w -> best.isPresent())
                    .ifPresent(w -> reasons.add("Skipping " + type.label() + " " + Times.label(w.time())
                            + ": " + w.reason().substring(w.reason().lastIndexOf(';') + 1).trim() + "."));
            if (best.isEmpty()) {
                current.stream().filter(s -> DayType.of(s.day()) == type)
                        .forEach(s -> proposed.add(new Slot(s.day(), s.time(), ScheduleSource.SMART, null)));
                continue;
            }
            learnedAny = true;
            LocalTime t = best.get().time();
            for (DayOfWeek d : type.days()) {
                boolean nearAnchor = anchors.stream().anyMatch(a -> a.day() == d
                        && Math.abs(a.time().toSecondOfDay() - t.toSecondOfDay()) < ANCHOR_GAP_MINUTES * 60);
                if (!nearAnchor) {
                    proposed.add(new Slot(d, t, ScheduleSource.SMART, null));
                }
            }
            reasons.add(0, "You usually practise " + type.label() + " at about this time ("
                    + best.get().reason().split("[;,]")[0] + ").");
        }
        if (!learnedAny || ScheduleFormatter.sameTimes(proposed, current)) {
            return Optional.empty();
        }
        return Optional.of(new Plan(proposed, String.join(" ", reasons)));
    }
}
