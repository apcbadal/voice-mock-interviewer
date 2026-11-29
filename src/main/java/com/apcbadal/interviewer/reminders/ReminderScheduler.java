package com.apcbadal.interviewer.reminders;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import com.apcbadal.interviewer.bot.BotMessenger;
import com.apcbadal.interviewer.bot.BotMessenger.Button;
import com.apcbadal.interviewer.config.InterviewerProperties;

/**
 * Sends reminders. Every minute: for each user outside quiet hours, a due slot fires once per local day
 * (a slot counts as due for 15 minutes, so a restart doesn't lose it), snoozed reminders come back, and
 * new smart-mode proposals go out. Every 10 minutes: unanswered reminders become IGNORED. Nightly: slots
 * are learned for everyone and smart users get proposals.
 *
 * A reminder is skipped, not delayed, if the user is in an interview or finished one in the last 90 minutes.
 */
@Component
public class ReminderScheduler {

    private static final Logger log = LoggerFactory.getLogger(ReminderScheduler.class);
    static final int DUE_WINDOW_MINUTES = 15;
    static final Duration RECENT_PRACTICE = Duration.ofMinutes(90);

    private final ReminderStore store;
    private final ActivityLog activity;
    private final PracticeStats stats;
    private final SmartSchedule smart;
    private final BotMessenger bot;
    private final Clock clock;
    private final InterviewerProperties.Reminders props;

    public ReminderScheduler(ReminderStore store, ActivityLog activity, PracticeStats stats, SmartSchedule smart,
                             BotMessenger bot, Clock clock, InterviewerProperties props) {
        this.store = store;
        this.activity = activity;
        this.stats = stats;
        this.smart = smart;
        this.bot = bot;
        this.clock = clock;
        this.props = props.reminders();
    }

    @Scheduled(fixedDelayString = "${interviewer.reminders.tick-ms:60000}", initialDelay = 45_000)
    public void tick() {
        if (!props.enabled()) {
            return;
        }
        Instant now = clock.instant();
        for (ReminderSettings s : store.activeUsers()) {
            try {
                tickUser(s, now);
            } catch (Exception e) {
                log.warn("Reminder tick failed for chat {}: {}", s.chatId(), e.getMessage());
            }
        }
        for (ReminderStore.Proposal p : store.undelivered()) {
            try {
                ReminderSettings s = store.settings(p.chatId());
                if (!s.quiet().contains(now.atZone(s.zone()).toLocalTime())) {
                    smart.deliver(p, s);
                }
            } catch (Exception e) {
                log.warn("Delivering reminder proposal {} failed: {}", p.id(), e.getMessage());
            }
        }
    }

    void tickUser(ReminderSettings s, Instant now) {
        ZonedDateTime local = now.atZone(s.zone());
        LocalDate today = local.toLocalDate();
        if (s.quiet().contains(local.toLocalTime()) || today.equals(s.skipDate())) {
            return;
        }
        List<ScheduleRow> rows = store.rows(s.chatId());
        for (ScheduleRow r : rows) {
            if (r.snoozedUntil() != null && !r.snoozedUntil().isAfter(now)) {
                store.snooze(r.id(), null);
                if (!activity.inInterview(s.chatId(), now)) {
                    send(s, r, true, now);
                }
                return;
            }
        }
        List<ScheduleRow> due = due(Schedules.effective(s.mode(), rows), local, now);
        if (due.isEmpty()) {
            return;
        }
        // marked first, so a failure while sending can't make it fire again a minute later
        store.markSent(due.stream().map(ScheduleRow::id).toList(), today);
        if (activity.inInterview(s.chatId(), now) || activity.completedSince(s.chatId(), now.minus(RECENT_PRACTICE))) {
            return;
        }
        send(s, due.get(0), false, now);
    }

    /** Rows due now: today's weekday, within the window after their time, not sent today, not paused. */
    static List<ScheduleRow> due(List<ScheduleRow> effective, ZonedDateTime local, Instant now) {
        LocalTime t = local.toLocalTime();
        List<ScheduleRow> out = new ArrayList<>();
        for (ScheduleRow r : effective) {
            if (r.day() != local.getDayOfWeek() || r.pausedAt(now) || local.toLocalDate().equals(r.lastSentOn())) {
                continue;
            }
            if (!t.isBefore(r.time()) && Duration.between(r.time(), t).toMinutes() < DUE_WINDOW_MINUTES) {
                out.add(r);
            }
        }
        return out;
    }

    private void send(ReminderSettings s, ScheduleRow row, boolean resend, Instant now) {
        long id = activity.reminderSent(s.chatId(), row.id(), row.time(), DayType.of(row.day()), resend);
        Optional<PracticeStats.Weakest> weak = stats.weakestTopic(s.chatId(), now);
        StringBuilder text = new StringBuilder(resend ? "⏰ Here's your snoozed reminder." : "⏰ Time to practise.");
        weak.ifPresent(w -> text.append("\nYour weakest topic lately is ").append(w.topic())
                .append(" (average ").append(w.average()).append("/10), a good one to work on."));
        text.append("\nA 3-question round takes about 10 minutes.");
        List<Button> first = new ArrayList<>();
        first.add(new Button("▶️ Start now", "Rs:" + id));
        weak.map(w -> "Rf:" + id + ":" + w.topic())
                .filter(data -> data.getBytes(java.nio.charset.StandardCharsets.UTF_8).length <= 64)
                .ifPresent(data -> first.add(new Button("🎯 " + weak.get().topic(), data)));
        List<Button> second = List.of(new Button("😴 Snooze 30m", "Rn:" + id), new Button("Skip today", "Rk:" + id));
        bot.buttons(s.chatId(), text.toString(), List.of(first, second));
    }

    @Scheduled(fixedDelay = 600_000, initialDelay = 120_000)
    public void housekeeping() {
        if (!props.enabled()) {
            return;
        }
        Instant now = clock.instant();
        try {
            int ignored = activity.markIgnored(now);
            int expired = store.expireProposals(now);
            store.clearEndedPauses(now);
            if (ignored + expired > 0) {
                log.info("Reminders: {} marked ignored, {} proposals expired", ignored, expired);
            }
        } catch (Exception e) {
            log.warn("Reminder housekeeping failed: {}", e.getMessage());
        }
    }

    /** 03:30 India time by default. Learning runs for everyone; proposals only for smart users. */
    @Scheduled(cron = "${interviewer.reminders.learn-cron:0 30 3 * * *}", zone = "${interviewer.reminders.zone:Asia/Kolkata}")
    public void nightly() {
        if (!props.enabled()) {
            return;
        }
        Instant now = clock.instant();
        int learned = 0, proposed = 0;
        for (ReminderSettings s : store.allUsers()) {
            try {
                smart.learn(s.chatId(), s);
                learned++;
                if (smart.propose(s.chatId(), s).isPresent()) {
                    proposed++;
                }
            } catch (Exception e) {
                log.warn("Slot learning failed for chat {}: {}", s.chatId(), e.getMessage());
            }
        }
        for (long chatId : store.practisedWithoutSettings(now.minus(SmartSchedule.WINDOW))) {
            try {
                smart.learn(chatId, ReminderSettings.defaults(chatId));
                learned++;
            } catch (Exception e) {
                log.warn("Slot learning failed for chat {}: {}", chatId, e.getMessage());
            }
        }
        log.info("Reminders nightly: learned slots for {} user(s), {} new proposal(s)", learned, proposed);
    }
}
