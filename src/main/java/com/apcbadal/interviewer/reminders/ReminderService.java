package com.apcbadal.interviewer.reminders;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import com.apcbadal.interviewer.bot.BotMessenger;
import com.apcbadal.interviewer.bot.BotMessenger.Button;
import com.apcbadal.interviewer.config.InterviewerProperties;
import com.apcbadal.interviewer.interview.InterviewService;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;

/**
 * Everything the user sees about reminders: the /reminders screen (mode, quiet hours, time zone),
 * plain-language changes through {@link ReminderAgent}, the questions that come back from it
 * (clarification, anchor or manual, nearest allowed time) and the buttons under each reminder.
 * All callback data starts with "R".
 */
@Service
public class ReminderService {

    private static final Logger log = LoggerFactory.getLogger(ReminderService.class);
    static final int SNOOZE_MINUTES = 30;
    private static final Duration TYPED_REPLY_WINDOW = Duration.ofMinutes(30);
    private static final Duration BUTTON_WINDOW = Duration.ofHours(24);

    static final List<String> ZONES = List.of("Asia/Kolkata", "Asia/Dubai", "Asia/Singapore", "Europe/London",
            "Europe/Berlin", "America/New_York", "America/Los_Angeles", "Australia/Sydney");
    static final List<String> QUIET_PRESETS = List.of("2200-0700", "2300-0700", "2300-0600", "0000-0800", "2100-0800");

    /** A question waiting for the user, kept in user_reminder_settings.pending (jsonb). */
    @JsonIgnoreProperties(ignoreUnknown = true)
    record Pending(String kind, Instant at, String message, String question, List<String> options,
                   List<Change> changes, LocalTime requested, LocalTime suggested) {
    }

    private final ReminderStore store;
    private final ActivityLog activity;
    private final ReminderAgent agent;
    private final ReminderGate gate;
    private final SmartSchedule smart;
    private final BotMessenger bot;
    private final InterviewService interviews;
    private final Clock clock;
    private final Set<Long> admins;
    private final ObjectMapper json = new ObjectMapper()
            .registerModule(new JavaTimeModule())
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    public ReminderService(ReminderStore store, ActivityLog activity, ReminderAgent agent, ReminderGate gate,
                           SmartSchedule smart, BotMessenger bot, InterviewService interviews, Clock clock,
                           InterviewerProperties props) {
        this.store = store;
        this.activity = activity;
        this.agent = agent;
        this.gate = gate;
        this.smart = smart;
        this.bot = bot;
        this.interviews = interviews;
        this.clock = clock;
        this.admins = props.bot().adminChatIdSet();
    }

    // ------------------------------------------------------------------ /reminders

    public void showSettings(long chatId, String note) {
        ReminderSettings s = store.settings(chatId);
        Instant now = clock.instant();
        List<ScheduleRow> rows = store.rows(chatId);
        StringBuilder sb = new StringBuilder("⏰ Practice reminders\n\n");
        sb.append("Mode: ").append(s.mode().label()).append(" (").append(s.mode().description()).append(")\n");
        if (s.mode() != ReminderMode.OFF) {
            sb.append("Times: ").append(ScheduleFormatter.format(Schedules.slots(Schedules.effective(s.mode(), rows)), s.zone(), now)).append("\n");
        }
        if (s.mode().isSmart()) {
            int days = smart.historyDays(chatId);
            if (days < SmartSchedule.READY_DAYS) {
                sb.append("Learning: ").append(days).append(" of ").append(SmartSchedule.READY_DAYS)
                        .append(" days so far, your manual times are used until then\n");
            } else if (rows.stream().noneMatch(r -> r.source() == ScheduleSource.SMART)) {
                sb.append("Learning: not enough sessions at a similar time yet, so your manual times are used\n");
            }
        }
        sb.append("Quiet hours: ").append(s.quiet().label()).append("\n");
        sb.append("Time zone: ").append(s.zone().getId()).append("\n\n");
        sb.append("To set times, just tell me: \"remind me weekdays at 9:30 pm\", \"move Friday to 10 pm\", "
                + "\"no reminders this weekend\" or \"show my reminders\".");
        if (note != null) {
            sb.append("\n\n").append(note);
        }
        List<Button> modes = new ArrayList<>();
        for (ReminderMode m : ReminderMode.values()) {
            modes.add(new Button((m == s.mode() ? "✓ " : "") + m.label(), "Rm:" + m.name()));
        }
        bot.buttons(chatId, sb.toString(), List.of(modes.subList(0, 2), modes.subList(2, 4),
                List.of(new Button("🌙 Quiet hours", "Rq"), new Button("🌍 Time zone", "Rz"))));
    }

    void onModeChosen(long chatId, ReminderMode mode) {
        ReminderSettings before = store.settings(chatId);
        store.setMode(chatId, mode);
        List<ScheduleRow> rows = store.rows(chatId);
        String manual = ScheduleFormatter.format(Schedules.slots(Schedules.effective(ReminderMode.MANUAL, rows)));
        boolean hasManual = rows.stream().anyMatch(r -> r.source() == ScheduleSource.MANUAL);
        String msg = switch (mode) {
            case OFF -> "Reminders are off. Your times are saved for when you turn them back on.";
            case MANUAL -> !hasManual
                    ? "Manual mode: no times yet. Tell me something like \"remind me weekdays at 9:30 pm\"."
                    : before.mode().isSmart()
                    ? "Manual mode: back to your own times, " + manual + ". Learned times are kept in case you switch back."
                    : "Manual mode: " + manual + ".";
            case SMART_SUGGEST, SMART_AUTO -> smartMessage(chatId, mode, hasManual ? manual : null);
        };
        bot.text(chatId, msg);
        if (mode.isSmart() && smart.ready(chatId)) {
            smart.learn(chatId, store.settings(chatId));
            smart.propose(chatId, store.settings(chatId)); // sent by the minute job, outside quiet hours
        }
    }

    private String smartMessage(long chatId, ReminderMode mode, String manual) {
        int days = smart.historyDays(chatId);
        String uses = manual == null ? "there are no reminders until then unless you add your own times."
                : "your manual times (" + manual + ") stay in use until then.";
        if (days < SmartSchedule.READY_DAYS) {
            return mode.label() + " on. I'm still learning when you practise (" + days + " of "
                    + SmartSchedule.READY_DAYS + " days so far), so " + uses;
        }
        return mode == ReminderMode.SMART_AUTO
                ? "Smart auto on. I'll move reminders to when you actually practise and tell you each time, with an Undo."
                : "Smart suggest on. When a better time shows up in your practice, I'll suggest it and you decide.";
    }

    // ------------------------------------------------------------------ free text

    /**
     * Returns true when the message was about reminders and has been answered. Called only outside an
     * interview question, before the tutor sees the text.
     */
    public boolean onText(long chatId, String text) {
        Optional<Pending> pending = pending(chatId);
        if (pending.isPresent() && fresh(pending.get(), TYPED_REPLY_WINDOW)) {
            switch (pending.get().kind()) {
                case "type_quiet" -> {
                    typedQuiet(chatId, text);
                    return true;
                }
                case "type_zone" -> {
                    typedZone(chatId, text);
                    return true;
                }
                case "clarify" -> {
                    clearPending(chatId);
                    // a typed reply that turns out not to be about reminders goes on to the tutor
                    return runAgent(chatId, withAnswer(pending.get(), text), false);
                }
                default -> {
                    // anchor / quiet questions are answered with buttons; a new message replaces them
                }
            }
        }
        ReminderIntent.Kind kind = ReminderIntent.of(text);
        if (kind == ReminderIntent.Kind.NONE) {
            return false;
        }
        if (kind == ReminderIntent.Kind.SETTINGS) {
            showSettings(chatId, null);
            return true;
        }
        if (!agent.enabled() || !(gate.open() || admins.contains(chatId))) {
            showSettings(chatId, "Setting times in plain language is being tested and switches on soon. "
                    + "Until then you can pick a mode, quiet hours and time zone here.");
            return true;
        }
        return runAgent(chatId, text, false);
    }

    private boolean runAgent(long chatId, String text, boolean answeringQuestion) {
        ReminderSettings s = store.settings(chatId);
        ZonedDateTime now = clock.instant().atZone(s.zone());
        List<Slot> current = Schedules.slots(Schedules.editable(s.mode(), store.rows(chatId)));
        ReminderTools tools = new ReminderTools(s, now, current);
        ReminderAgent.Run run = agent.run(text, tools, now);
        log.info("Reminder agent for chat {}: {} calls, {} rounds, {} ms{}", chatId, tools.calls().size(), run.rounds(),
                run.millis(), run.failed() ? ", error " + run.error() : "");
        if (tools.calls().isEmpty()) {
            if (run.failed()) {
                bot.text(chatId, "I couldn't work that out just now. Try again in a minute, or open /reminders.");
                return true;
            }
            if (!answeringQuestion) {
                return false; // not about reminders after all: let the tutor answer it
            }
            bot.text(chatId, "I didn't catch a time there. Try \"weekdays at 9:30 pm\", or open /reminders.");
            return true;
        }
        respond(chatId, s, tools, text);
        return true;
    }

    private void respond(long chatId, ReminderSettings s, ReminderTools tools, String message) {
        clearPending(chatId);
        List<Change> changes = tools.changes();

        if (tools.clarification() != null) {
            apply(chatId, changes.stream().filter(c -> !c.schedules()).toList(), ScheduleSource.MANUAL);
            ReminderTools.Clarification q = tools.clarification();
            savePending(chatId, new Pending("clarify", clock.instant(), message, q.question(), q.options(), null, null, null));
            List<List<Button>> rows = new ArrayList<>();
            List<Button> row = new ArrayList<>();
            for (int i = 0; i < q.options().size(); i++) {
                row.add(new Button(q.options().get(i), "Rc:" + i));
            }
            rows.add(row);
            bot.buttons(chatId, q.question() + "\n(Tap one, or type your answer.)", rows);
            return;
        }

        if (s.mode().isSmart() && changes.stream().anyMatch(Change::schedules)) {
            savePending(chatId, new Pending("anchor", clock.instant(), message, null, null, changes, null, null));
            String extra = tools.quietRejection() == null ? ""
                    : "\n\n(" + Times.label(tools.quietRejection().requested()) + " is inside your quiet hours, so I left it out.)";
            List<Slot> asked = new ArrayList<>();
            changes.stream().filter(Change::schedules)
                    .forEach(c -> c.days().forEach(d -> asked.add(new Slot(d, c.time(), ScheduleSource.MANUAL, null))));
            bot.buttons(chatId, "You asked for " + ScheduleFormatter.format(asked) + ". You're in " + s.mode().label()
                            + " mode, which picks times from your practice. Keep this as a fixed time that learning "
                            + "never moves, or switch to Manual and use only your own times?" + extra,
                    List.of(List.of(new Button("⚓ Keep as fixed time", "Ra:a")),
                            List.of(new Button("✋ Switch to Manual", "Ra:m"), new Button("Cancel", "Rx"))));
            return;
        }

        List<String> lines = new ArrayList<>();
        boolean adds = changes.stream().anyMatch(Change::schedules);
        if (s.mode() == ReminderMode.OFF && adds) {
            store.setMode(chatId, ReminderMode.MANUAL);
            lines.add("Reminders were off, so I turned them back on in Manual mode.");
        }
        apply(chatId, changes, ScheduleSource.MANUAL);
        lines.addAll(tools.confirmations());

        List<List<Button>> buttons = null;
        ReminderTools.QuietRejection qr = tools.quietRejection();
        if (qr != null) {
            ReminderSettings now = store.settings(chatId);
            lines.add(Times.label(qr.requested()) + " is inside your quiet hours (" + now.quiet().label()
                    + "), when I never send anything. The nearest allowed time is " + Times.label(qr.suggested()) + ".");
            savePending(chatId, new Pending("quiet", clock.instant(), message, null, null, qr.changes(), qr.requested(), qr.suggested()));
            buttons = List.of(List.of(new Button("Use " + Times.label(qr.suggested()), "Ru")),
                    List.of(new Button("🌙 Change quiet hours", "Rq"), new Button("Cancel", "Rx")));
        }
        if (!changes.isEmpty() || tools.listed()) {
            lines.add("Your reminders: " + currentSchedule(chatId) + ".");
        }
        if (!lines.isEmpty()) {
            String text = String.join("\n", lines);
            if (buttons == null) {
                bot.text(chatId, text);
            } else {
                bot.buttons(chatId, text, buttons);
            }
        }
        if (tools.showSettings()) {
            showSettings(chatId, null);
        }
    }

    /** Writes the changes the tools decided on. New times get {@code addSource}. */
    void apply(long chatId, List<Change> changes, ScheduleSource addSource) {
        for (Change c : changes) {
            switch (c.op()) {
                case ADD -> c.days().forEach(d -> store.addRow(chatId, d, c.time(), addSource));
                case DELETE -> store.deleteRow(chatId, c.days().get(0), c.time(), c.source());
                case DELETE_ALL -> store.deleteAllRows(chatId);
                case PAUSE -> {
                    ZoneId zone = store.settings(chatId).zone();
                    store.pause(chatId, c.days(), c.lastDay().plusDays(1).atStartOfDay(zone).toInstant());
                }
                case RESUME -> store.resume(chatId);
                case QUIET -> store.setQuiet(chatId, new QuietHours(c.quietStart(), c.quietEnd()));
                case ZONE -> store.setZone(chatId, ZoneId.of(c.zone()));
            }
        }
    }

    private String currentSchedule(long chatId) {
        ReminderSettings s = store.settings(chatId);
        return ScheduleFormatter.format(Schedules.slots(Schedules.effective(s.mode(), store.rows(chatId))), s.zone(), clock.instant());
    }

    // ------------------------------------------------------------------ buttons

    public static boolean handles(String data) {
        return data != null && data.startsWith("R");
    }

    public void onCallback(long chatId, String data) {
        String[] p = data.split(":", 3);
        String head = p[0];
        switch (head) {
            case "Rset" -> showSettings(chatId, null);
            case "Rm" -> ReminderMode.parse(arg(p, 1)).ifPresent(m -> onModeChosen(chatId, m));
            case "Rq" -> quietButton(chatId, arg(p, 1));
            case "Rz" -> zoneButton(chatId, data.length() > 3 ? data.substring(3) : null);
            case "Rc" -> clarificationButton(chatId, arg(p, 1));
            case "Ra" -> anchorButton(chatId, arg(p, 1));
            case "Ru" -> useSuggestedTime(chatId);
            case "Rx" -> {
                clearPending(chatId);
                bot.text(chatId, "OK, nothing changed.");
            }
            case "Rs" -> reminderButton(chatId, "start", arg(p, 1), null);
            case "Rf" -> reminderButton(chatId, "focus", arg(p, 1), arg(p, 2));
            case "Rn" -> reminderButton(chatId, "snooze", arg(p, 1), null);
            case "Rk" -> reminderButton(chatId, "skip", arg(p, 1), null);
            case "Rp" -> {
                try {
                    smart.answer(chatId, arg(p, 1), Long.parseLong(arg(p, 2)));
                } catch (NumberFormatException e) {
                    bot.text(chatId, "Send /reminders to see your settings.");
                }
            }
            default -> log.debug("Unknown reminder callback {}", data);
        }
    }

    private void quietButton(long chatId, String arg) {
        if (arg == null) {
            List<List<Button>> rows = new ArrayList<>();
            List<Button> row = new ArrayList<>();
            for (String preset : QUIET_PRESETS) {
                row.add(new Button(presetLabel(preset), "Rq:" + preset));
                if (row.size() == 2) {
                    rows.add(row);
                    row = new ArrayList<>();
                }
            }
            row.add(new Button("✏️ Type my own", "Rq:type"));
            rows.add(row);
            bot.buttons(chatId, "Quiet hours: when I never send reminders. Now " + store.settings(chatId).quiet().label() + ".", rows);
            return;
        }
        if (arg.equals("type")) {
            savePending(chatId, new Pending("type_quiet", clock.instant(), null, null, null, null, null, null));
            bot.text(chatId, "Send your quiet hours, for example 23:00-07:00 or 11 pm - 7 am.");
            return;
        }
        parsePreset(arg).ifPresentOrElse(q -> setQuiet(chatId, q), () -> bot.text(chatId, "Send /reminders to try again."));
    }

    private void typedQuiet(long chatId, String text) {
        Optional<QuietHours> q = parseQuiet(text);
        if (q.isEmpty()) {
            bot.text(chatId, "I couldn't read that. Send it like 23:00-07:00, or /reminders to cancel.");
            return;
        }
        clearPending(chatId);
        setQuiet(chatId, q.get());
    }

    private void setQuiet(long chatId, QuietHours q) {
        String problem = ReminderTools.validateQuiet(q);
        if (problem != null) {
            bot.text(chatId, problem + " Try again with /reminders.");
            return;
        }
        store.setQuiet(chatId, q);
        ReminderSettings s = store.settings(chatId);
        List<Slot> blocked = Schedules.slots(Schedules.effective(s.mode(), store.rows(chatId))).stream()
                .filter(x -> q.contains(x.time())).toList();
        bot.text(chatId, "Quiet hours are now " + q.label() + "."
                + (blocked.isEmpty() ? "" : " " + ScheduleFormatter.format(blocked) + " falls inside them and won't be sent until you move it."));
    }

    private void zoneButton(long chatId, String arg) {
        if (arg == null) {
            List<List<Button>> rows = new ArrayList<>();
            for (int i = 0; i < ZONES.size(); i += 2) {
                rows.add(List.of(new Button(ZONES.get(i), "Rz:" + ZONES.get(i)), new Button(ZONES.get(i + 1), "Rz:" + ZONES.get(i + 1))));
            }
            rows.add(List.of(new Button("✏️ Type a city or zone", "Rz:type")));
            bot.buttons(chatId, "Your time zone is " + store.settings(chatId).zone().getId() + ". Reminder times are local to it.", rows);
            return;
        }
        if (arg.equals("type")) {
            savePending(chatId, new Pending("type_zone", clock.instant(), null, null, null, null, null, null));
            bot.text(chatId, "Send your city or time zone, for example London or Europe/London.");
            return;
        }
        findZone(arg).ifPresentOrElse(z -> setZone(chatId, z), () -> bot.text(chatId, "Unknown time zone. Send /reminders to try again."));
    }

    private void typedZone(long chatId, String text) {
        Optional<ZoneId> z = findZone(text);
        if (z.isEmpty()) {
            bot.text(chatId, "I don't know that one. Try a big city near you (e.g. Mumbai → Asia/Kolkata) or a zone like Europe/London.");
            return;
        }
        clearPending(chatId);
        setZone(chatId, z.get());
    }

    private void setZone(long chatId, ZoneId zone) {
        store.setZone(chatId, zone);
        bot.text(chatId, "Time zone set to " + zone.getId() + ". Your reminders keep the same local times.");
    }

    private void clarificationButton(long chatId, String index) {
        Optional<Pending> p = pending(chatId).filter(x -> "clarify".equals(x.kind()));
        if (p.isEmpty() || !fresh(p.get(), BUTTON_WINDOW)) {
            bot.text(chatId, "That question has expired. Just tell me the time again.");
            return;
        }
        int i;
        try {
            i = Integer.parseInt(index);
        } catch (NumberFormatException e) {
            return;
        }
        if (i < 0 || i >= p.get().options().size()) {
            return;
        }
        clearPending(chatId);
        runAgent(chatId, withAnswer(p.get(), p.get().options().get(i)), true);
    }

    private static String withAnswer(Pending p, String answer) {
        return p.message() + "\n(You asked: \"" + p.question() + "\" The user answered: \"" + answer + "\")";
    }

    private void anchorButton(long chatId, String choice) {
        Optional<Pending> p = pending(chatId).filter(x -> "anchor".equals(x.kind()));
        if (p.isEmpty() || !fresh(p.get(), BUTTON_WINDOW)) {
            bot.text(chatId, "That question has expired. Send the change again.");
            return;
        }
        clearPending(chatId);
        if ("m".equals(choice)) {
            store.setMode(chatId, ReminderMode.MANUAL);
            apply(chatId, p.get().changes(), ScheduleSource.MANUAL);
            bot.text(chatId, "Switched to Manual. Your reminders: " + currentSchedule(chatId) + ".");
        } else {
            apply(chatId, p.get().changes(), ScheduleSource.ANCHOR);
            bot.text(chatId, "Kept as a fixed time. Your reminders: " + currentSchedule(chatId) + ".");
        }
    }

    private void useSuggestedTime(long chatId) {
        Optional<Pending> p = pending(chatId).filter(x -> "quiet".equals(x.kind()));
        if (p.isEmpty() || !fresh(p.get(), BUTTON_WINDOW)) {
            bot.text(chatId, "That suggestion has expired. Send the change again.");
            return;
        }
        clearPending(chatId);
        ReminderSettings s = store.settings(chatId);
        if (p.get().changes().stream().anyMatch(c -> c.time() != null && s.quiet().contains(c.time()))) {
            bot.text(chatId, "Your quiet hours changed since then. Send the change again.");
            return;
        }
        apply(chatId, p.get().changes(), s.mode().isSmart() ? ScheduleSource.ANCHOR : ScheduleSource.MANUAL);
        bot.text(chatId, "Done. Your reminders: " + currentSchedule(chatId) + ".");
    }

    /** Start now, focus on the weak topic, Snooze 30m, Skip today. */
    private void reminderButton(long chatId, String action, String idText, String topic) {
        long id;
        try {
            id = Long.parseLong(idText);
        } catch (NumberFormatException e) {
            return;
        }
        Optional<ActivityLog.Reminder> r = activity.reminder(id).filter(x -> x.chatId() == chatId);
        if (r.isEmpty()) {
            return;
        }
        ReminderSettings s = store.settings(chatId);
        Instant now = clock.instant();
        switch (action) {
            case "start" -> interviews.startInterview(chatId, null);
            case "focus" -> interviews.startInterview(chatId, topic);
            case "snooze" -> {
                if (!activity.answer(id, chatId, ActivityLog.Type.SNOOZED, SNOOZE_MINUTES)) {
                    bot.text(chatId, "Already handled.");
                    return;
                }
                Instant at = now.plus(Duration.ofMinutes(SNOOZE_MINUTES));
                LocalTime local = at.atZone(s.zone()).toLocalTime();
                if (s.quiet().contains(local) || r.get().scheduleId() == null) {
                    bot.text(chatId, "That would land in your quiet hours, so I'll skip this one. See you next time.");
                    return;
                }
                store.snooze(r.get().scheduleId(), at);
                bot.text(chatId, "OK, I'll remind you again at " + Times.label(local) + ".");
            }
            case "skip" -> {
                if (!activity.answer(id, chatId, ActivityLog.Type.SKIPPED, null)) {
                    bot.text(chatId, "Already handled.");
                    return;
                }
                LocalDate today = now.atZone(s.zone()).toLocalDate();
                store.setSkipDate(chatId, today);
                bot.text(chatId, "Skipped for today. I'll be back at your next reminder time.");
            }
            default -> {
            }
        }
    }

    // ------------------------------------------------------------------ parsing

    private static final Pattern LOOSE_TIME = Pattern.compile("(\\d{1,2})(?:[:.](\\d{2}))?\\s*(am|pm)?");

    /** "23:00-07:00", "11 pm - 7 am", "23:00 to 7:00". */
    static Optional<QuietHours> parseQuiet(String text) {
        String t = text.toLowerCase(Locale.ROOT).replace("–", "-").replace("—", "-").replace(" to ", "-").replace(" se ", "-");
        String[] parts = t.split("-");
        if (parts.length != 2) {
            return Optional.empty();
        }
        Optional<LocalTime> a = looseTime(parts[0]);
        Optional<LocalTime> b = looseTime(parts[1]);
        return a.isPresent() && b.isPresent() ? Optional.of(new QuietHours(a.get(), b.get())) : Optional.empty();
    }

    static Optional<LocalTime> looseTime(String s) {
        Matcher m = LOOSE_TIME.matcher(s.trim());
        if (!m.matches()) {
            return Optional.empty();
        }
        int h = Integer.parseInt(m.group(1));
        int min = m.group(2) == null ? 0 : Integer.parseInt(m.group(2));
        String ampm = m.group(3);
        if (ampm != null) {
            if (h < 1 || h > 12) {
                return Optional.empty();
            }
            h = h % 12 + ("pm".equals(ampm) ? 12 : 0);
        }
        if (h > 23 || min > 59) {
            return Optional.empty();
        }
        return Optional.of(LocalTime.of(h, min));
    }

    private static Optional<QuietHours> parsePreset(String p) {
        if (p == null || !p.matches("\\d{4}-\\d{4}")) {
            return Optional.empty();
        }
        return Optional.of(new QuietHours(LocalTime.of(Integer.parseInt(p.substring(0, 2)), Integer.parseInt(p.substring(2, 4))),
                LocalTime.of(Integer.parseInt(p.substring(5, 7)), Integer.parseInt(p.substring(7, 9)))));
    }

    private static String presetLabel(String p) {
        return parsePreset(p).map(QuietHours::label).orElse(p);
    }

    /** An IANA id, or a city: "London" → Europe/London, "new york" → America/New_York. */
    static Optional<ZoneId> findZone(String text) {
        if (text == null || text.isBlank()) {
            return Optional.empty();
        }
        Optional<ZoneId> exact = ReminderTools.parseZone(text.trim());
        if (exact.isPresent()) {
            return exact;
        }
        String city = text.trim().replace(' ', '_').toLowerCase(Locale.ROOT);
        Set<String> aliases = Set.of("mumbai", "delhi", "new_delhi", "bangalore", "bengaluru", "chennai", "hyderabad",
                "pune", "kolkata", "india", "ist");
        if (aliases.contains(city)) {
            return Optional.of(ZoneId.of("Asia/Kolkata"));
        }
        return ZoneId.getAvailableZoneIds().stream()
                .filter(id -> id.contains("/") && id.toLowerCase(Locale.ROOT).endsWith("/" + city))
                .sorted()
                .findFirst()
                .map(ZoneId::of);
    }

    private static String arg(String[] parts, int i) {
        return parts.length > i ? parts[i] : null;
    }

    // ------------------------------------------------------------------ pending

    private Optional<Pending> pending(long chatId) {
        String raw = store.settings(chatId).pendingJson();
        if (raw == null || raw.isBlank() || raw.equals("null")) {
            return Optional.empty();
        }
        try {
            return Optional.of(json.readValue(raw, Pending.class));
        } catch (Exception e) {
            log.warn("Unreadable pending reminder state for chat {}: {}", chatId, e.getMessage());
            clearPending(chatId);
            return Optional.empty();
        }
    }

    private boolean fresh(Pending p, Duration window) {
        return p.at() != null && p.at().plus(window).isAfter(clock.instant());
    }

    private void savePending(long chatId, Pending p) {
        try {
            store.setPending(chatId, json.writeValueAsString(p));
        } catch (Exception e) {
            log.warn("Could not save pending reminder state: {}", e.getMessage());
        }
    }

    private void clearPending(long chatId) {
        if (store.settings(chatId).pendingJson() != null) {
            store.setPending(chatId, null);
        }
    }
}
