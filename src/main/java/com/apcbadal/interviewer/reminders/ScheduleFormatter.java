package com.apcbadal.interviewer.reminders;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** Prints a schedule the way a person would say it: "Mon–Fri 9:30 pm, Sun 10:00 am". */
public final class ScheduleFormatter {

    private static final DateTimeFormatter PAUSE_DAY = DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH);

    private ScheduleFormatter() {
    }

    public static String format(Collection<Slot> slots) {
        return format(slots, ReminderSettings.DEFAULT_ZONE, null);
    }

    /** Pauses still in force at {@code now} are shown with the day reminders come back. */
    public static String format(Collection<Slot> slots, ZoneId zone, Instant now) {
        if (slots == null || slots.isEmpty()) {
            return "no reminders";
        }
        record Key(LocalTime time, boolean anchor, String pause) {
        }
        Map<Key, Set<DayOfWeek>> groups = new LinkedHashMap<>();
        for (Slot s : slots) {
            String pause = null;
            if (now != null && s.pausedUntil() != null && s.pausedUntil().isAfter(now)) {
                // pausedUntil is the start of the first day back; show the last paused day
                pause = PAUSE_DAY.format(s.pausedUntil().minusSeconds(1).atZone(zone));
            }
            groups.computeIfAbsent(new Key(s.time(), s.source() == ScheduleSource.ANCHOR, pause),
                    k -> EnumSet.noneOf(DayOfWeek.class)).add(s.day());
        }
        List<Map.Entry<Key, Set<DayOfWeek>>> sorted = new ArrayList<>(groups.entrySet());
        sorted.sort(Comparator.<Map.Entry<Key, Set<DayOfWeek>>>comparingInt(e -> e.getValue().iterator().next().getValue())
                .thenComparing(e -> e.getKey().time()));
        List<String> parts = new ArrayList<>();
        for (var e : sorted) {
            String part = days(e.getValue()) + " " + Times.label(e.getKey().time());
            if (e.getKey().anchor()) {
                part += " (fixed)";
            }
            if (e.getKey().pause() != null) {
                part += " (paused till " + e.getKey().pause() + ")";
            }
            parts.add(part);
        }
        return String.join(", ", parts);
    }

    /** Mon–Fri, Sat, Sun, Every day, Mon, Wed, Fri. Runs of three or more days get a range. */
    public static String days(Set<DayOfWeek> days) {
        if (days.size() == 7) {
            return "Every day";
        }
        List<String> out = new ArrayList<>();
        DayOfWeek[] all = DayOfWeek.values();
        int i = 0;
        while (i < all.length) {
            if (!days.contains(all[i])) {
                i++;
                continue;
            }
            int j = i;
            while (j + 1 < all.length && days.contains(all[j + 1])) {
                j++;
            }
            if (j - i >= 2) {
                out.add(Times.shortName(all[i]) + "–" + Times.shortName(all[j]));
            } else {
                for (int k = i; k <= j; k++) {
                    out.add(Times.shortName(all[k]));
                }
            }
            i = j + 1;
        }
        return String.join(", ", out);
    }

    /** For the model: "MON 21:30, TUE 21:30 (paused until 2026-11-30)". */
    public static String forModel(Collection<Slot> slots, ZoneId zone, Instant now) {
        if (slots == null || slots.isEmpty()) {
            return "none";
        }
        return slots.stream()
                .sorted(Comparator.comparing(Slot::day).thenComparing(Slot::time))
                .map(s -> Times.code(s.day()) + " " + Times.hhmm(s.time())
                        + (s.source() == ScheduleSource.ANCHOR ? " (fixed)" : "")
                        + (now != null && s.pausedUntil() != null && s.pausedUntil().isAfter(now)
                        ? " (paused, back on " + s.pausedUntil().atZone(zone).toLocalDate() + ")" : ""))
                .reduce((a, b) -> a + ", " + b)
                .orElse("none");
    }

    static boolean sameTimes(Collection<Slot> a, Collection<Slot> b) {
        return Objects.equals(keys(a), keys(b));
    }

    private static Set<String> keys(Collection<Slot> slots) {
        Set<String> out = new java.util.TreeSet<>();
        slots.forEach(s -> out.add(s.day().getValue() + "@" + s.time()));
        return out;
    }
}
