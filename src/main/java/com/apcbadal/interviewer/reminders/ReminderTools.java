package com.apcbadal.interviewer.reminders;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;

import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;

/**
 * The tools the reminder agent can call. One instance per message, holding that user's settings and a
 * working copy of their schedule, so a second call in the same message sees the first one's effect.
 *
 * Every argument is validated here (days, HH:mm, dates, quiet hours, time zones). A valid call adds a
 * {@link Change}; nothing is written until {@link ReminderService} applies the changes. In an eval the
 * changes are just compared and dropped.
 */
public class ReminderTools {

    /** A tool call with normalised arguments. countsForEval is false for calls rejected as malformed. */
    public record Call(String tool, Map<String, Object> args, boolean ok, boolean countsForEval, String result) {
    }

    public record Clarification(String question, List<String> options) {
    }

    /** A time inside quiet hours: the changes to make if the user accepts the suggested time instead. */
    public record QuietRejection(LocalTime requested, LocalTime suggested, List<Change> changes) {
    }

    static final int MAX_PER_DAY = 3;
    static final int MAX_PAUSE_DAYS = 90;
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH);

    private final ReminderSettings settings;
    private final ZonedDateTime now;
    private final List<Slot> working;
    private QuietHours quiet;
    private ZoneId zone;

    private final List<Change> changes = new ArrayList<>();
    private final List<String> confirmations = new ArrayList<>();
    private final List<Call> calls = new ArrayList<>();
    private Clarification clarification;
    private QuietRejection quietRejection;
    private boolean showSettings;
    private boolean listed;
    private boolean stopped;

    /** @param current the reminders that fire now (what "my Friday reminder" refers to) */
    public ReminderTools(ReminderSettings settings, ZonedDateTime now, List<Slot> current) {
        this.settings = settings;
        this.now = now;
        this.working = new ArrayList<>(current);
        this.quiet = settings.quiet();
        this.zone = settings.zone();
    }

    // ------------------------------------------------------------------ results

    public List<Change> changes() {
        return changes;
    }

    public List<String> confirmations() {
        return confirmations;
    }

    public List<Call> calls() {
        return calls;
    }

    public Clarification clarification() {
        return clarification;
    }

    public QuietRejection quietRejection() {
        return quietRejection;
    }

    public boolean showSettings() {
        return showSettings;
    }

    public boolean listed() {
        return listed;
    }

    /** True once the turn is over: a question for the user, a quiet-hours rejection or the settings screen. */
    public boolean stopped() {
        return stopped;
    }

    public List<Slot> working() {
        return working;
    }

    // ------------------------------------------------------------------ tools

    @Tool(name = "set_reminder", description = """
            Add a weekly practice reminder at one time on the given days. Use one call per distinct time. \
            Days: MON TUE WED THU FRI SAT SUN (WEEKDAYS, WEEKENDS and DAILY also work). \
            time: 24-hour HH:mm in the user's local time, e.g. 21:30.""")
    public String setReminder(@ToolParam(description = "Days, e.g. [\"MON\",\"WED\"]") List<String> days,
                              @ToolParam(description = "Local time, 24-hour HH:mm") String time) {
        Map<String, Object> args = new LinkedHashMap<>();
        if (stopped) {
            return ignored();
        }
        Optional<Set<DayOfWeek>> d = parseDays(days);
        Optional<LocalTime> t = Times.parse(time);
        args.put("days", d.map(ReminderTools::codes).orElse(days == null ? List.of() : days));
        args.put("time", t.map(Times::hhmm).orElse(String.valueOf(time)));
        if (d.isEmpty()) {
            return invalid("set_reminder", args, "Unknown or missing days " + days + ". Use MON..SUN.");
        }
        if (t.isEmpty()) {
            return invalid("set_reminder", args, "Time must be 24-hour HH:mm, e.g. 21:30. Got: " + time);
        }
        List<DayOfWeek> list = new ArrayList<>(d.get());
        if (quiet.contains(t.get())) {
            return rejectQuiet("set_reminder", args, t.get(), List.of(Change.add(list, null)));
        }
        for (DayOfWeek day : list) {
            long onDay = working.stream().filter(s -> s.day() == day && !s.time().equals(t.get())).count();
            if (onDay >= MAX_PER_DAY) {
                return invalid("set_reminder", args, Times.code(day) + " already has " + MAX_PER_DAY
                        + " reminders, the most allowed. Ask the user which one to replace.");
            }
        }
        for (DayOfWeek day : list) {
            if (working.stream().noneMatch(s -> s.day() == day && s.time().equals(t.get()))) {
                working.add(new Slot(day, t.get(), ScheduleSource.MANUAL, null));
            }
        }
        changes.add(Change.add(list, t.get()));
        confirmations.add("Added " + ScheduleFormatter.days(d.get()) + " " + Times.label(t.get()) + ".");
        return ok("set_reminder", args, "Done. Reminders now: " + current());
    }

    @Tool(name = "update_reminder", description = """
            Move an existing reminder to a new time. day: the day of the reminder to move (MON..SUN, or WEEKDAYS \
            to move each weekday's reminder). fromTime: its current HH:mm, needed only when that day has more than \
            one reminder. toTime: the new 24-hour HH:mm.""")
    public String updateReminder(@ToolParam(description = "Day of the reminder, e.g. FRI") String day,
                                 @ToolParam(description = "Current time HH:mm, only if the day has several", required = false) String fromTime,
                                 @ToolParam(description = "New time, 24-hour HH:mm") String toTime) {
        Map<String, Object> args = new LinkedHashMap<>();
        if (stopped) {
            return ignored();
        }
        Optional<Set<DayOfWeek>> d = Times.parseDay(day);
        Optional<LocalTime> from = fromTime == null || fromTime.isBlank() ? Optional.empty() : Times.parse(fromTime);
        Optional<LocalTime> to = Times.parse(toTime);
        args.put("day", d.map(ReminderTools::codes).orElse(List.of(String.valueOf(day))));
        from.ifPresent(f -> args.put("fromTime", Times.hhmm(f)));
        args.put("toTime", to.map(Times::hhmm).orElse(String.valueOf(toTime)));
        if (d.isEmpty()) {
            return invalid("update_reminder", args, "Unknown day " + day + ". Use MON..SUN.");
        }
        if (fromTime != null && !fromTime.isBlank() && from.isEmpty()) {
            return invalid("update_reminder", args, "fromTime must be HH:mm. Got: " + fromTime);
        }
        if (to.isEmpty()) {
            return invalid("update_reminder", args, "toTime must be 24-hour HH:mm, e.g. 22:00. Got: " + toTime);
        }
        List<Slot> moving = new ArrayList<>();
        for (DayOfWeek dd : d.get()) {
            List<Slot> onDay = working.stream()
                    .filter(s -> s.day() == dd && (from.isEmpty() || s.time().equals(from.get()))).toList();
            if (onDay.isEmpty()) {
                if (d.get().size() == 1) {
                    return invalid("update_reminder", args, Times.code(dd) + " has no reminder"
                            + from.map(f -> " at " + Times.hhmm(f)).orElse("") + ". Current reminders: " + current()
                            + ". To add one, use set_reminder.");
                }
                continue;
            }
            if (onDay.size() > 1) {
                return invalid("update_reminder", args, Times.code(dd) + " has " + onDay.size() + " reminders ("
                        + onDay.stream().map(s -> Times.hhmm(s.time())).reduce((a, b) -> a + ", " + b).orElse("")
                        + "). Pass fromTime, or ask the user which one.");
            }
            moving.add(onDay.get(0));
        }
        if (moving.isEmpty()) {
            return invalid("update_reminder", args, "None of those days has a reminder. Current: " + current());
        }
        List<Change> planned = new ArrayList<>();
        moving.forEach(s -> planned.add(Change.delete(s.day(), s.time(), s.source())));
        List<DayOfWeek> days = moving.stream().map(Slot::day).toList();
        if (quiet.contains(to.get())) {
            planned.add(Change.add(days, null));
            return rejectQuiet("update_reminder", args, to.get(), planned);
        }
        planned.add(Change.add(days, to.get()));
        working.removeAll(moving);
        days.forEach(dd -> working.add(new Slot(dd, to.get(), ScheduleSource.MANUAL, null)));
        changes.addAll(planned);
        String fromLabel = moving.stream().map(s -> Times.label(s.time())).distinct().reduce((a, b) -> a + "/" + b).orElse("");
        confirmations.add("Moved " + ScheduleFormatter.days(EnumSet.copyOf(days)) + " " + fromLabel + " to "
                + Times.label(to.get()) + ".");
        return ok("update_reminder", args, "Done. Reminders now: " + current());
    }

    @Tool(name = "delete_reminder", description = """
            Remove reminders. all=true removes every reminder. Otherwise pass days (MON..SUN) and/or time \
            (HH:mm) to remove the matching ones.""")
    public String deleteReminder(@ToolParam(description = "Days to remove, e.g. [\"WED\"]", required = false) List<String> days,
                                 @ToolParam(description = "Only reminders at this HH:mm", required = false) String time,
                                 @ToolParam(description = "true to remove every reminder", required = false) Boolean all) {
        Map<String, Object> args = new LinkedHashMap<>();
        if (stopped) {
            return ignored();
        }
        if (Boolean.TRUE.equals(all)) {
            args.put("all", true);
            working.clear();
            changes.add(Change.deleteAll());
            confirmations.add("Removed all your reminders.");
            return ok("delete_reminder", args, "Done. No reminders left.");
        }
        Optional<Set<DayOfWeek>> d = days == null || days.isEmpty() ? Optional.empty() : parseDays(days);
        Optional<LocalTime> t = time == null || time.isBlank() ? Optional.empty() : Times.parse(time);
        d.ifPresent(x -> args.put("days", codes(x)));
        t.ifPresent(x -> args.put("time", Times.hhmm(x)));
        if (days != null && !days.isEmpty() && d.isEmpty()) {
            return invalid("delete_reminder", args, "Unknown days " + days + ". Use MON..SUN.");
        }
        if (time != null && !time.isBlank() && t.isEmpty()) {
            return invalid("delete_reminder", args, "time must be HH:mm. Got: " + time);
        }
        if (d.isEmpty() && t.isEmpty()) {
            return invalid("delete_reminder", args, "Pass days, time, or all=true.");
        }
        List<Slot> gone = working.stream()
                .filter(s -> d.map(x -> x.contains(s.day())).orElse(true) && t.map(x -> x.equals(s.time())).orElse(true))
                .toList();
        if (gone.isEmpty()) {
            return invalid("delete_reminder", args, "No reminder matches. Current reminders: " + current());
        }
        working.removeAll(gone);
        gone.forEach(s -> changes.add(Change.delete(s.day(), s.time(), s.source())));
        confirmations.add("Removed " + ScheduleFormatter.format(gone) + ".");
        return ok("delete_reminder", args, "Done. Reminders now: " + current());
    }

    @Tool(name = "list_reminders", description = "Show the user their reminders.")
    public String listReminders() {
        if (stopped) {
            return ignored();
        }
        listed = true;
        return ok("list_reminders", new LinkedHashMap<>(), "Reminders: " + current() + ". They will be shown to the user.");
    }

    @Tool(name = "pause_reminders", description = """
            Skip reminders for a while; they come back by themselves. lastDay: the last date with no reminders, \
            YYYY-MM-DD, worked out from the current date. days: only these weekdays (e.g. [\"SAT\",\"SUN\"] for a \
            weekend); leave out to pause all.""")
    public String pauseReminders(@ToolParam(description = "Last paused date, YYYY-MM-DD") String lastDay,
                                 @ToolParam(description = "Only these days, e.g. [\"SAT\",\"SUN\"]", required = false) List<String> days) {
        Map<String, Object> args = new LinkedHashMap<>();
        if (stopped) {
            return ignored();
        }
        Optional<Set<DayOfWeek>> d = days == null || days.isEmpty() ? Optional.empty() : parseDays(days);
        LocalDate last;
        try {
            last = LocalDate.parse(lastDay == null ? "" : lastDay.trim());
        } catch (Exception e) {
            last = null;
        }
        args.put("lastDay", last == null ? String.valueOf(lastDay) : last.toString());
        d.ifPresent(x -> args.put("days", codes(x)));
        if (days != null && !days.isEmpty() && d.isEmpty()) {
            return invalid("pause_reminders", args, "Unknown days " + days + ". Use MON..SUN.");
        }
        LocalDate today = now.toLocalDate();
        if (last == null) {
            return invalid("pause_reminders", args, "lastDay must be a date YYYY-MM-DD. Today is " + today + ".");
        }
        if (last.isBefore(today)) {
            return invalid("pause_reminders", args, "lastDay " + last + " is in the past. Today is " + today + ".");
        }
        if (last.isAfter(today.plusDays(MAX_PAUSE_DAYS))) {
            return invalid("pause_reminders", args, "A pause can last at most " + MAX_PAUSE_DAYS
                    + " days. For longer, the user can turn reminders off in /reminders.");
        }
        Instant until = last.plusDays(1).atStartOfDay(zone).toInstant();
        for (int i = 0; i < working.size(); i++) {
            Slot s = working.get(i);
            if (d.map(x -> x.contains(s.day())).orElse(true)) {
                working.set(i, s.withPausedUntil(until));
            }
        }
        changes.add(Change.pause(d.map(x -> (List<DayOfWeek>) new ArrayList<>(x)).orElse(null), last));
        String what = d.map(x -> ScheduleFormatter.days(x) + " reminders").orElse("All reminders");
        confirmations.add(what + " are paused until " + DAY.format(last) + ". They start again by themselves after that.");
        return ok("pause_reminders", args, "Done. Paused until the end of " + last + ".");
    }

    @Tool(name = "resume_reminders", description = "End every pause now, so reminders are sent again.")
    public String resumeReminders() {
        if (stopped) {
            return ignored();
        }
        working.replaceAll(s -> s.withPausedUntil(null));
        changes.add(Change.resume());
        confirmations.add("Your reminders are back on.");
        return ok("resume_reminders", new LinkedHashMap<>(), "Done. No pauses left.");
    }

    @Tool(name = "ask_clarification", description = """
            Ask the user one short question when the time or days are unclear. options: 2 to 4 short answers \
            shown as buttons, e.g. ["6 pm", "8 pm", "10 pm"]. Ends your turn.""")
    public String askClarification(@ToolParam(description = "One short question") String question,
                                   @ToolParam(description = "2 to 4 short options") List<String> options) {
        Map<String, Object> args = new LinkedHashMap<>();
        if (stopped) {
            return ignored();
        }
        List<String> opts = options == null ? List.of() : options.stream()
                .filter(o -> o != null && !o.isBlank())
                .map(o -> o.trim().length() > 24 ? o.trim().substring(0, 24) : o.trim())
                .distinct().limit(4).toList();
        args.put("question", question);
        args.put("options", opts);
        if (question == null || question.isBlank() || opts.size() < 2) {
            return invalid("ask_clarification", args, "Give a question and 2 to 4 options.");
        }
        clarification = new Clarification(question.trim(), opts);
        stopped = true;
        return ok("ask_clarification", args, "Asked. Stop now and wait for the user.");
    }

    @Tool(name = "set_quiet_hours", description = """
            Set the hours when no reminder is ever sent, e.g. start 23:00 end 07:00. 24-hour HH:mm.""")
    public String setQuietHours(@ToolParam(description = "Start, HH:mm") String start,
                                @ToolParam(description = "End, HH:mm") String end) {
        Map<String, Object> args = new LinkedHashMap<>();
        if (stopped) {
            return ignored();
        }
        Optional<LocalTime> s = Times.parse(start);
        Optional<LocalTime> e = Times.parse(end);
        args.put("start", s.map(Times::hhmm).orElse(String.valueOf(start)));
        args.put("end", e.map(Times::hhmm).orElse(String.valueOf(end)));
        if (s.isEmpty() || e.isEmpty()) {
            return invalid("set_quiet_hours", args, "start and end must be 24-hour HH:mm, e.g. 23:00 and 07:00.");
        }
        QuietHours q = new QuietHours(s.get(), e.get());
        String problem = validateQuiet(q);
        if (problem != null) {
            return invalid("set_quiet_hours", args, problem);
        }
        quiet = q;
        changes.add(Change.quiet(q.start(), q.end()));
        StringBuilder c = new StringBuilder("Quiet hours are now " + q.label() + ".");
        List<Slot> blocked = working.stream().filter(x -> q.contains(x.time())).toList();
        if (!blocked.isEmpty()) {
            c.append(" ").append(ScheduleFormatter.format(blocked))
                    .append(blocked.size() == 1 ? " falls" : " fall").append(" inside them and won't be sent until moved.");
        }
        confirmations.add(c.toString());
        return ok("set_quiet_hours", args, "Done.");
    }

    @Tool(name = "set_timezone", description = "Set the user's time zone, an IANA name such as Asia/Kolkata or Europe/London.")
    public String setTimezone(@ToolParam(description = "IANA time zone, e.g. Europe/London") String zone) {
        Map<String, Object> args = new LinkedHashMap<>();
        if (stopped) {
            return ignored();
        }
        args.put("zone", String.valueOf(zone).trim());
        Optional<ZoneId> z = parseZone(zone);
        if (z.isEmpty()) {
            return invalid("set_timezone", args, "Not an IANA time zone: " + zone + ". Use e.g. Europe/London.");
        }
        this.zone = z.get();
        args.put("zone", z.get().getId());
        changes.add(Change.zone(z.get().getId()));
        confirmations.add("Time zone set to " + z.get().getId() + ". Reminders keep the same local times.");
        return ok("set_timezone", args, "Done.");
    }

    @Tool(name = "show_settings", description = "Show the reminder settings screen, where the user picks the reminder mode.")
    public String showSettingsTool() {
        if (stopped) {
            return ignored();
        }
        showSettings = true;
        stopped = true;
        return ok("show_settings", new LinkedHashMap<>(), "Shown. Stop now.");
    }

    // ------------------------------------------------------------------ helpers

    /** Shared with the settings screen. Returns the problem, or null if fine. */
    public static String validateQuiet(QuietHours q) {
        if (q.start().equals(q.end())) {
            return "Start and end can't be the same.";
        }
        if (q.lengthMinutes() > 16 * 60) {
            return "Quiet hours can be at most 16 hours, so there is still time left for reminders.";
        }
        return null;
    }

    public static Optional<ZoneId> parseZone(String zone) {
        if (zone == null || zone.isBlank()) {
            return Optional.empty();
        }
        String z = zone.trim();
        if (!z.contains("/") && !z.equals("UTC")) {
            return Optional.empty();
        }
        try {
            return Optional.of(ZoneId.of(z));
        } catch (Exception e) {
            return Optional.empty();
        }
    }

    private String current() {
        return ScheduleFormatter.forModel(working, zone, now.toInstant());
    }

    private static Optional<Set<DayOfWeek>> parseDays(List<String> days) {
        if (days == null || days.isEmpty()) {
            return Optional.empty();
        }
        Set<DayOfWeek> out = EnumSet.noneOf(DayOfWeek.class);
        for (String s : days) {
            Optional<Set<DayOfWeek>> d = Times.parseDay(s);
            if (d.isEmpty()) {
                return Optional.empty();
            }
            out.addAll(d.get());
        }
        return Optional.of(out);
    }

    static List<String> codes(Set<DayOfWeek> days) {
        TreeSet<DayOfWeek> sorted = new TreeSet<>(days);
        return sorted.stream().map(Times::code).toList();
    }

    private String rejectQuiet(String tool, Map<String, Object> args, LocalTime requested, List<Change> planned) {
        LocalTime suggested = quiet.nearestAllowed(requested);
        List<Change> withSuggestion = planned.stream()
                .map(c -> c.op() == Change.Op.ADD ? c.withTime(suggested) : c).toList();
        quietRejection = new QuietRejection(requested, suggested, withSuggestion);
        stopped = true;
        String msg = "Rejected: " + Times.hhmm(requested) + " is inside quiet hours (" + Times.hhmm(quiet.start())
                + "-" + Times.hhmm(quiet.end()) + "). The user will be offered " + Times.hhmm(suggested)
                + ". Stop now and do not pick another time.";
        calls.add(new Call(tool, args, false, true, msg));
        return msg;
    }

    private String ok(String tool, Map<String, Object> args, String result) {
        calls.add(new Call(tool, args, true, true, result));
        return result;
    }

    private String invalid(String tool, Map<String, Object> args, String reason) {
        calls.add(new Call(tool, args, false, false, reason));
        return "Rejected: " + reason;
    }

    private String ignored() {
        return "Stopped: this turn is over, make no more calls.";
    }

    ReminderSettings settings() {
        return settings;
    }
}
