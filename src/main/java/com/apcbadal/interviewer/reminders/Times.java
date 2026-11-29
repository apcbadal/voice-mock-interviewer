package com.apcbadal.interviewer.reminders;

import java.time.DayOfWeek;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.time.format.TextStyle;
import java.util.EnumSet;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Parsing and printing of days and times. The model sends HH:mm and MON..SUN; anything else is rejected. */
public final class Times {

    private static final Pattern HH_MM = Pattern.compile("^([01]?\\d|2[0-3]):([0-5]\\d)(?::00)?$");
    private static final DateTimeFormatter LABEL = DateTimeFormatter.ofPattern("h:mm a", Locale.ENGLISH);
    private static final DateTimeFormatter HHMM = DateTimeFormatter.ofPattern("HH:mm");

    private Times() {
    }

    /** "21:30" or "9:30" (24-hour). */
    public static Optional<LocalTime> parse(String s) {
        if (s == null) {
            return Optional.empty();
        }
        Matcher m = HH_MM.matcher(s.trim());
        if (!m.matches()) {
            return Optional.empty();
        }
        return Optional.of(LocalTime.of(Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2))));
    }

    /** "9:30 pm". */
    public static String label(LocalTime t) {
        return LABEL.format(t).toLowerCase(Locale.ENGLISH);
    }

    /** "21:30", what the model sees. */
    public static String hhmm(LocalTime t) {
        return HHMM.format(t);
    }

    /** MON, Monday, mon, plus WEEKDAYS, WEEKEND(S), DAILY / EVERYDAY / ALL. Empty when unknown. */
    public static Optional<Set<DayOfWeek>> parseDay(String s) {
        if (s == null || s.isBlank()) {
            return Optional.empty();
        }
        String u = s.trim().toUpperCase(Locale.ROOT).replace(" ", "").replace("_", "").replace("-", "");
        switch (u) {
            case "WEEKDAY", "WEEKDAYS":
                return Optional.of(DayType.WEEKDAY.days());
            case "WEEKEND", "WEEKENDS":
                return Optional.of(DayType.WEEKEND.days());
            case "DAILY", "EVERYDAY", "ALL", "ALLDAYS":
                return Optional.of(EnumSet.allOf(DayOfWeek.class));
            default:
                break;
        }
        for (DayOfWeek d : DayOfWeek.values()) {
            if (d.name().equals(u) || d.name().substring(0, 3).equals(u)
                    || (u.length() >= 3 && d.name().startsWith(u))) {
                return Optional.of(EnumSet.of(d));
            }
        }
        return Optional.empty();
    }

    /** "MON". */
    public static String code(DayOfWeek d) {
        return d.name().substring(0, 3);
    }

    /** "Mon". */
    public static String shortName(DayOfWeek d) {
        return d.getDisplayName(TextStyle.SHORT, Locale.ENGLISH);
    }
}
