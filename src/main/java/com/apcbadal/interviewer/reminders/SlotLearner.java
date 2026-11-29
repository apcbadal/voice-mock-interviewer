package com.apcbadal.interviewer.reminders;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Learns when a user actually practises. Plain statistics, no LLM, so it is cheap, repeatable and testable.
 *
 * For weekdays and weekends separately: completed sessions of the last 28 days are bucketed by the hour
 * they started in, each weighted by recency (half-life 14 days). An hour needs at least 3 sessions to
 * count. The best one or two become slots, timed 10 minutes before the typical start (rounded down to a
 * quarter hour) and moved out of quiet hours. Then reminder history adjusts them:
 * a slot whose last 3 reminders were ignored is marked weak (the planner uses the next one), and a slot
 * whose last 3 reminders were all snoozed by the same amount moves later by that amount.
 */
public final class SlotLearner {

    public static final int WINDOW_DAYS = 28;
    public static final int MIN_SESSIONS = 3;
    public static final double HALF_LIFE_DAYS = 14.0;
    public static final int STREAK = 3;
    public static final int MAX_SLOTS = 2;
    static final int LEAD_MINUTES = 10;
    /** A reminder belongs to a slot if it was sent this close to the slot's time. */
    static final int MATCH_MINUTES = 45;

    public enum Outcome { STARTED, SNOOZED, SKIPPED, IGNORED }

    public record ReminderResult(DayType dayType, LocalTime slotTime, Instant sentAt, Outcome outcome, Integer minutes) {
    }

    public record LearnedSlot(DayType dayType, int rank, LocalTime time, int sessions, double score, boolean weak,
                              String reason) {
    }

    private SlotLearner() {
    }

    /**
     * @param sessionStarts local start times of completed sessions (any range; older than 28 days is ignored)
     * @param reminders     answered first-send reminders (pending ones are left out by the caller)
     */
    public static List<LearnedSlot> learn(List<ZonedDateTime> sessionStarts, List<ReminderResult> reminders,
                                          LocalDate today, QuietHours quiet) {
        List<LearnedSlot> out = new ArrayList<>();
        for (DayType type : DayType.values()) {
            out.addAll(learnDayType(type, sessionStarts, reminders, today, quiet));
        }
        return out;
    }

    private static List<LearnedSlot> learnDayType(DayType type, List<ZonedDateTime> starts, List<ReminderResult> reminders,
                                                  LocalDate today, QuietHours quiet) {
        record Point(int minuteOfDay, double weight) {
        }
        Map<Integer, List<Point>> byHour = new TreeMap<>();
        LocalDate first = today.minusDays(WINDOW_DAYS - 1);
        for (ZonedDateTime s : starts) {
            LocalDate d = s.toLocalDate();
            if (d.isBefore(first) || d.isAfter(today) || DayType.of(d.getDayOfWeek()) != type) {
                continue;
            }
            long age = ChronoUnit.DAYS.between(d, today);
            double w = Math.pow(0.5, age / HALF_LIFE_DAYS);
            byHour.computeIfAbsent(s.getHour(), h -> new ArrayList<>()).add(new Point(s.getHour() * 60 + s.getMinute(), w));
        }

        record Candidate(int hour, List<Point> points, double weight) {
        }
        List<Candidate> candidates = new ArrayList<>();
        byHour.forEach((h, pts) -> {
            if (pts.size() >= MIN_SESSIONS) {
                candidates.add(new Candidate(h, pts, pts.stream().mapToDouble(Point::weight).sum()));
            }
        });
        candidates.sort(Comparator.comparingDouble(Candidate::weight).reversed()
                .thenComparing(Comparator.comparingInt((Candidate c) -> c.points().size()).reversed())
                .thenComparingInt(Candidate::hour));

        List<LearnedSlot> out = new ArrayList<>();
        int rank = 1;
        for (Candidate c : candidates) {
            if (rank > MAX_SLOTS) {
                break;
            }
            // weighted median start, a little earlier so the reminder comes before the usual practice
            List<Point> sorted = new ArrayList<>(c.points());
            sorted.sort(Comparator.comparingInt(Point::minuteOfDay));
            double half = c.weight() / 2, acc = 0;
            int median = sorted.get(0).minuteOfDay();
            for (Point p : sorted) {
                acc += p.weight();
                if (acc >= half) {
                    median = p.minuteOfDay();
                    break;
                }
            }
            int minute = Math.max(0, median - LEAD_MINUTES);
            minute -= minute % 15;
            LocalTime time = LocalTime.of(minute / 60, minute % 60);
            String reason = c.points().size() + " sessions around " + Times.label(LocalTime.of(median / 60, median % 60))
                    + " on " + type.label() + " in the last 4 weeks";
            if (quiet.contains(time)) {
                time = quiet.nearestAllowed(time);
                reason += ", moved out of quiet hours";
            }
            // the reminder history of this slot, newest first
            LocalTime slot = time;
            List<ReminderResult> near = reminders.stream()
                    .filter(r -> r.dayType() == type && r.outcome() != null && r.slotTime() != null
                            && Math.min(QuietHours.circularMinutes(r.slotTime(), slot), QuietHours.circularMinutes(slot, r.slotTime()))
                            <= MATCH_MINUTES)
                    .sorted(Comparator.comparing(ReminderResult::sentAt).reversed())
                    .limit(STREAK)
                    .toList();
            boolean weak = false;
            if (near.size() == STREAK && near.stream().allMatch(r -> r.outcome() == Outcome.IGNORED)) {
                weak = true;
                reason += "; the reminder was ignored " + STREAK + " times in a row";
            } else if (near.size() == STREAK && near.stream().allMatch(r -> r.outcome() == Outcome.SNOOZED
                    && r.minutes() != null && r.minutes() > 0 && r.minutes().equals(near.get(0).minutes()))) {
                int by = near.get(0).minutes();
                LocalTime later = time.plusMinutes(by);
                if (!quiet.contains(later) && later.isAfter(time)) {
                    time = later;
                    reason += "; moved " + by + " min later because you snooze it by that much";
                }
            }
            out.add(new LearnedSlot(type, rank++, time, c.points().size(), Math.round(c.weight() * 100) / 100.0, weak, reason));
        }
        return out;
    }

    /** Maps a logged reminder to the learner's input; null while it is still unanswered. */
    public static ReminderResult result(ActivityLog.Reminder r) {
        if (r.answer() == null || r.dayType() == null) {
            return null;
        }
        Outcome o = switch (r.answer()) {
            case SESSION_STARTED, SESSION_COMPLETED -> Outcome.STARTED;
            case SNOOZED -> Outcome.SNOOZED;
            case SKIPPED -> Outcome.SKIPPED;
            case IGNORED -> Outcome.IGNORED;
            default -> null;
        };
        return o == null ? null : new ReminderResult(r.dayType(), r.slotTime(), r.sentAt(), o, r.minutes());
    }
}
