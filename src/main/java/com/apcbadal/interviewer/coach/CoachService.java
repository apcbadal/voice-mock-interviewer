package com.apcbadal.interviewer.coach;

import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import com.apcbadal.interviewer.bot.BotMessenger;
import com.apcbadal.interviewer.config.InterviewerProperties;
import com.apcbadal.interviewer.domain.UserProfile;
import com.apcbadal.interviewer.profile.ProfileService;
import com.apcbadal.interviewer.reminders.PracticeStats;
import com.apcbadal.interviewer.reminders.ReminderSettings;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;

import jakarta.annotation.PreDestroy;

/**
 * Orchestrates the Coach: every Sunday evening it builds a brief for each user who practised that
 * week, hands it to the {@link CoachAgent}, stores the report and sends it. /report asks on demand.
 * Runs on its own thread so a long batch never delays the app's other scheduled jobs.
 */
@Service
public class CoachService {

    private static final Logger log = LoggerFactory.getLogger(CoachService.class);
    private static final Duration ON_DEMAND_REUSE = Duration.ofHours(20);
    static final int DEFAULT_HOUR = 18;

    private final CoachBriefBuilder briefs;
    private final CoachAgent coach;
    private final CoachStore store;
    private final ProfileService profiles;
    private final BotMessenger bot;
    private final InterviewerProperties.Coach props;
    private final PracticeStats practice;
    private final ObjectMapper json = new ObjectMapper()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> new Thread(r, "coach"));

    public CoachService(CoachBriefBuilder briefs, CoachAgent coach, CoachStore store, ProfileService profiles,
                        BotMessenger bot, InterviewerProperties props, PracticeStats practice) {
        this.practice = practice;
        this.briefs = briefs;
        this.coach = coach;
        this.store = store;
        this.profiles = profiles;
        this.bot = bot;
        this.props = props.coach();
    }

    @PreDestroy
    void shutdown() {
        worker.shutdownNow();
    }

    /**
     * Runs hourly (COACH_CRON). Each user gets the weekly report on Sunday in their own time zone, at
     * their best weekend practice time if one was learned, else at 18:00, and never in quiet hours.
     */
    @Scheduled(cron = "${interviewer.coach.cron:0 5 * * * *}", zone = "${interviewer.coach.zone:Asia/Kolkata}")
    public void weekly() {
        if (!props.enabled()) {
            return;
        }
        worker.submit(() -> {
            Instant now = Instant.now();
            List<Long> due = store.dueForWeeklyReport(props.minAnswers(), now.minus(CoachBriefBuilder.WEEK)).stream()
                    .filter(chatId -> sendsNow(chatId, now)).toList();
            if (due.isEmpty()) {
                return;
            }
            log.info("Coach: weekly reports for {} user(s)", due.size());
            for (long chatId : due) {
                try {
                    writeAndSend(chatId, "weekly");
                    Thread.sleep(props.delayMs());
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    return;
                } catch (Exception e) {
                    log.warn("Coach: report for chat {} failed: {}", chatId, e.getMessage());
                }
            }
        });
    }

    /** Sunday, local time at or after the user's send hour, outside quiet hours. */
    private boolean sendsNow(long chatId, Instant now) {
        try {
            ReminderSettings s = practice.settings(chatId);
            ZonedDateTime local = now.atZone(s.zone());
            int hour = practice.bestWeekendTime(chatId).map(LocalTime::getHour).orElse(DEFAULT_HOUR);
            return local.getDayOfWeek() == DayOfWeek.SUNDAY && local.getHour() >= hour
                    && !s.quiet().contains(local.toLocalTime());
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** /report, /report on, /report off. */
    public void command(long chatId, String arg) {
        String a = arg == null ? "" : arg.trim().toLowerCase();
        if (a.equals("off")) {
            store.setWeeklyReport(chatId, false);
            bot.text(chatId, "Weekly reports are off. Send /report on to get them again, or /report for one now.");
            return;
        }
        if (a.equals("on")) {
            store.setWeeklyReport(chatId, true);
            bot.text(chatId, "Weekly reports are on. You'll get one every Sunday after a week with practice, "
                    + "at your best weekend practice time (or 6 pm).");
            return;
        }
        if (!props.enabled()) {
            bot.text(chatId, "Reports are switched off on this bot.");
            return;
        }
        Optional<CoachStore.Stored> recent = store.latest(chatId, ON_DEMAND_REUSE);
        if (recent.isPresent()) {
            try {
                bot.text(chatId, json.readValue(recent.get().reportJson(), CoachReport.class).toMessage());
                return;
            } catch (Exception e) {
                log.warn("Stored coach report {} unreadable: {}", recent.get().id(), e.getMessage());
            }
        }
        bot.text(chatId, "📈 Writing your report for the last 7 days…");
        worker.submit(() -> {
            try {
                if (!writeAndSend(chatId, "on_demand")) {
                    bot.text(chatId, "No answers in the last 7 days yet. Do an /interview and ask again.");
                }
            } catch (Exception e) {
                log.warn("Coach: on-demand report for chat {} failed: {}", chatId, e.getMessage());
                bot.text(chatId, "Couldn't write the report right now. Try again in a few minutes.");
            }
        });
    }

    /** Returns false when there was nothing to report on. */
    private boolean writeAndSend(long chatId, String kind) {
        UserProfile profile = profiles.find(chatId).orElse(null);
        CoachBrief brief = briefs.build(chatId, profile, Instant.now());
        if (brief.isEmpty()) {
            return false;
        }
        CoachAgent.Written w = coach.write(brief);
        store.save(chatId, kind, brief.from(), brief.to(), w.model(), w.promptVersion(),
                coach.toJson(brief), coach.toJson(w.report()));
        bot.text(chatId, w.report().toMessage(brief.practice()));
        return true;
    }
}
