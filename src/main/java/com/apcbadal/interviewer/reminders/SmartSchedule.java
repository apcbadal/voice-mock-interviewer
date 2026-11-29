package com.apcbadal.interviewer.reminders;

import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import com.apcbadal.interviewer.bot.BotMessenger;
import com.apcbadal.interviewer.bot.BotMessenger.Button;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Smart mode: learns slots every night (in every mode) and, for smart users, turns them into schedule
 * changes. SMART_SUGGEST asks first (Accept / Keep current / Choose other); SMART_AUTO applies the change
 * and offers Undo for 24 hours. At most one proposal per user per week, and a schedule the user turned
 * down isn't offered again for four weeks.
 */
@Component
public class SmartSchedule {

    private static final Logger log = LoggerFactory.getLogger(SmartSchedule.class);

    public static final int READY_DAYS = 7;
    static final Duration WINDOW = Duration.ofDays(SlotLearner.WINDOW_DAYS);
    static final Duration WEEK = Duration.ofDays(7);
    static final Duration UNDO = Duration.ofHours(24);

    /** jsonb shape of a schedule in reminder_proposals: {"day": 1, "time": "21:30"}. */
    record SlotJson(int day, String time) {
    }

    private final ReminderStore store;
    private final ActivityLog activity;
    private final BotMessenger bot;
    private final Clock clock;
    private final ObjectMapper json = new ObjectMapper();

    public SmartSchedule(ReminderStore store, ActivityLog activity, BotMessenger bot, Clock clock) {
        this.store = store;
        this.activity = activity;
        this.bot = bot;
        this.clock = clock;
    }

    // ------------------------------------------------------------------ learning

    /** Whole days since the user's first recorded session; Smart mode needs {@link #READY_DAYS}. */
    public int historyDays(long chatId) {
        return activity.firstActivity(chatId)
                .map(first -> (int) Duration.between(first, clock.instant()).toDays())
                .orElse(0);
    }

    public boolean ready(long chatId) {
        return historyDays(chatId) >= READY_DAYS;
    }

    public List<SlotLearner.LearnedSlot> learn(long chatId, ReminderSettings s) {
        Instant now = clock.instant();
        List<SlotLearner.ReminderResult> results = activity.reminders(chatId, now.minus(WINDOW)).stream()
                .map(SlotLearner::result).filter(Objects::nonNull).toList();
        List<SlotLearner.LearnedSlot> slots = SlotLearner.learn(
                activity.completedSessionStarts(chatId, now.minus(WINDOW), s.zone()), results,
                now.atZone(s.zone()).toLocalDate(), s.quiet());
        store.saveLearned(chatId, slots);
        return slots;
    }

    // ------------------------------------------------------------------ proposals

    /** Creates a proposal if smart mode is on and the learned schedule differs. Delivered by the minute job. */
    public Optional<Long> propose(long chatId, ReminderSettings s) {
        Instant now = clock.instant();
        if (!s.mode().isSmart() || !ready(chatId) || store.proposedSince(chatId, now.minus(WEEK))) {
            return Optional.empty();
        }
        List<ScheduleRow> rows = store.rows(chatId);
        List<Slot> anchors = slotsOf(rows, ScheduleSource.ANCHOR);
        List<Slot> smart = slotsOf(rows, ScheduleSource.SMART);
        List<Slot> current = smart.isEmpty() ? slotsOf(rows, ScheduleSource.MANUAL) : smart;
        Optional<SmartPlanner.Plan> plan = SmartPlanner.plan(store.learned(chatId), current, anchors);
        if (plan.isEmpty()) {
            return Optional.empty();
        }
        String proposed = toJson(plan.get().proposed());
        if (store.turnedDown(chatId, proposed, now.minus(WINDOW))) {
            return Optional.empty();
        }
        long id = store.addProposal(chatId, s.mode(), toJson(smart), proposed, plan.get().reason());
        log.info("Smart reminders: proposal {} for chat {}", id, chatId);
        return Optional.of(id);
    }

    /** Shows a new proposal (suggest) or applies it with an Undo (auto). Caller checks quiet hours. */
    public void deliver(ReminderStore.Proposal p, ReminderSettings s) {
        if (!s.mode().isSmart()) {
            store.setProposalStatus(p.id(), "expired", null);
            return;
        }
        List<ScheduleRow> rows = store.rows(p.chatId());
        String before = ScheduleFormatter.format(Schedules.slots(Schedules.effective(s.mode(), rows)));
        List<Slot> proposed = fromJson(p.proposedJson());
        List<Slot> after = new ArrayList<>(proposed);
        after.addAll(slotsOf(rows, ScheduleSource.ANCHOR));
        if (s.mode() == ReminderMode.SMART_AUTO) {
            store.replaceSmart(p.chatId(), proposed);
            store.markScheduleChanged(p.chatId(), clock.instant());
            store.setProposalStatus(p.id(), "applied", clock.instant().plus(UNDO));
            bot.buttons(p.chatId(), "🔁 I moved your reminders to when you practise.\n" + p.reason()
                            + "\n\nBefore: " + before + "\nNow: " + ScheduleFormatter.format(after)
                            + "\n\nYou can undo this for 24 hours.",
                    List.of(List.of(new Button("↩️ Undo", "Rp:u:" + p.id()))));
        } else {
            store.setProposalStatus(p.id(), "pending", null);
            bot.buttons(p.chatId(), "💡 New reminder times?\n" + p.reason()
                            + "\n\nNow: " + before + "\nSuggested: " + ScheduleFormatter.format(after),
                    List.of(List.of(new Button("✅ Accept", "Rp:a:" + p.id()), new Button("Keep current", "Rp:k:" + p.id())),
                            List.of(new Button("Choose other", "Rp:o:" + p.id()))));
        }
    }

    /** Accept, Keep current, Choose other, Undo. */
    public void answer(long chatId, String action, long proposalId) {
        Optional<ReminderStore.Proposal> found = store.proposal(proposalId).filter(p -> p.chatId() == chatId);
        if (found.isEmpty()) {
            bot.text(chatId, "That suggestion is no longer available. Send /reminders to see your settings.");
            return;
        }
        ReminderStore.Proposal p = found.get();
        Instant now = clock.instant();
        switch (action) {
            case "a" -> {
                if (!"pending".equals(p.status())) {
                    bot.text(chatId, "That suggestion was already answered.");
                    return;
                }
                store.replaceSmart(chatId, fromJson(p.proposedJson()));
                store.markScheduleChanged(chatId, now);
                store.setProposalStatus(p.id(), "accepted", null);
                bot.text(chatId, "Done. Your reminders: " + current(chatId) + ".");
            }
            case "k" -> {
                if ("pending".equals(p.status())) {
                    store.setProposalStatus(p.id(), "kept", null);
                }
                bot.text(chatId, "Keeping your current times: " + current(chatId) + ". I won't suggest these times again soon.");
            }
            case "o" -> {
                if ("pending".equals(p.status())) {
                    store.setProposalStatus(p.id(), "other", null);
                }
                bot.text(chatId, "Tell me the times you'd like, for example \"weekdays at 8 pm\". In Smart mode I'll ask "
                        + "whether to keep them as fixed times that learning never moves.");
            }
            case "u" -> {
                if (!"applied".equals(p.status())) {
                    bot.text(chatId, "Nothing to undo here.");
                    return;
                }
                if (p.undoUntil() == null || now.isAfter(p.undoUntil())) {
                    bot.text(chatId, "The 24-hour undo has run out. Send /reminders to switch to Manual or set your own times.");
                    return;
                }
                store.replaceSmart(chatId, fromJson(p.previousJson()));
                store.setProposalStatus(p.id(), "undone", null);
                bot.text(chatId, "Undone. Your reminders: " + current(chatId) + ".");
            }
            default -> bot.text(chatId, "Send /reminders to see your settings.");
        }
    }

    private String current(long chatId) {
        ReminderSettings s = store.settings(chatId);
        return ScheduleFormatter.format(Schedules.slots(Schedules.effective(s.mode(), store.rows(chatId))), s.zone(), clock.instant());
    }

    // ------------------------------------------------------------------ helpers

    private static List<Slot> slotsOf(List<ScheduleRow> rows, ScheduleSource source) {
        return rows.stream().filter(r -> r.source() == source).map(r -> new Slot(r.day(), r.time(), r.source(), null)).toList();
    }

    /** Sorted, so equal schedules give equal jsonb. */
    String toJson(List<Slot> slots) {
        List<SlotJson> out = slots.stream()
                .sorted(Comparator.comparing(Slot::day).thenComparing(Slot::time))
                .map(s -> new SlotJson(s.day().getValue(), Times.hhmm(s.time())))
                .distinct().toList();
        try {
            return json.writeValueAsString(out);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    List<Slot> fromJson(String s) {
        try {
            List<SlotJson> in = json.readValue(s == null ? "[]" : s, new TypeReference<List<SlotJson>>() {
            });
            return in.stream().map(j -> new Slot(DayOfWeek.of(j.day()), LocalTime.parse(j.time()), ScheduleSource.SMART, null)).toList();
        } catch (Exception e) {
            throw new IllegalStateException("Bad schedule json: " + e.getMessage(), e);
        }
    }
}
