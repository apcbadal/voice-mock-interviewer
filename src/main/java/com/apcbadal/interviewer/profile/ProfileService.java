package com.apcbadal.interviewer.profile;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.apcbadal.interviewer.agent.AgentTraceStore;
import com.apcbadal.interviewer.bot.BotMessenger;
import com.apcbadal.interviewer.coach.CoachStore;
import com.apcbadal.interviewer.bot.BotMessenger.Button;
import com.apcbadal.interviewer.domain.Category;
import com.apcbadal.interviewer.domain.Role;
import com.apcbadal.interviewer.domain.StackItem;
import com.apcbadal.interviewer.domain.UserProfile;
import com.apcbadal.interviewer.profile.OnboardingFlow.Step;
import com.apcbadal.interviewer.reminders.ReminderStore;
import com.apcbadal.interviewer.repo.AttemptRepository;
import com.apcbadal.interviewer.repo.SessionRepository;
import com.apcbadal.interviewer.repo.StackItemRepository;
import com.apcbadal.interviewer.repo.UserProfileRepository;
import com.apcbadal.interviewer.tutor.TutorRepository;

/**
 * Who the user is and what they want to be interviewed on: role, level and a tiered tech stack.
 * Also runs the button-based onboarding (/setup).
 */
@Service
public class ProfileService {

    private static final Logger log = LoggerFactory.getLogger(ProfileService.class);
    private static final int MAX_NAME_LENGTH = 40;
    /** Profiles of users who blocked the bot are deleted after this long. */
    static final Duration INACTIVE_RETENTION = Duration.ofDays(90);

    private final UserProfileRepository profiles;
    private final StackItemRepository stack;
    private final AttemptRepository attempts;
    private final SessionRepository sessions;
    private final TutorRepository tutor;
    private final TopicNormalizer normalizer;
    private final BotMessenger bot;

    private final AgentTraceStore agentTraces;
    private final CoachStore coachReports;
    private final ReminderStore reminders;

    public ProfileService(UserProfileRepository profiles, StackItemRepository stack, AttemptRepository attempts,
                          SessionRepository sessions, TutorRepository tutor, TopicNormalizer normalizer,
                          BotMessenger bot, AgentTraceStore agentTraces, CoachStore coachReports,
                          ReminderStore reminders) {
        this.reminders = reminders;
        this.agentTraces = agentTraces;
        this.coachReports = coachReports;
        this.profiles = profiles;
        this.stack = stack;
        this.attempts = attempts;
        this.sessions = sessions;
        this.tutor = tutor;
        this.normalizer = normalizer;
        this.bot = bot;
    }

    public Optional<UserProfile> find(long chatId) {
        return profiles.findById(chatId);
    }

    public UserProfile save(UserProfile profile) {
        return profiles.save(profile);
    }

    public List<StackItem> stackOf(long chatId) {
        return stack.findByChatIdOrderByTierAscIdAsc(chatId);
    }

    // ------------------------------------------------------------------ onboarding

    public void startOnboarding(long chatId, String telegramName) {
        UserProfile p = profiles.findById(chatId).orElseGet(() -> new UserProfile(chatId, telegramName));
        boolean existing = p.getRole() != null;
        p.setRole(null);
        p.setOnboardingStep(-1);
        p.setAwaitingInput(null);
        p.markActive();
        profiles.save(p);
        stack.deleteByChatId(chatId);

        String intro = existing ? "Let's redo your profile.\n\n"
                : "👋 Welcome! Two minutes of setup and I'll tailor every interview to you.\n\n";
        String current = p.getDisplayName() != null && !p.getDisplayName().isBlank() ? p.getDisplayName() : telegramName;
        if (current != null && !current.isBlank()) {
            bot.buttons(chatId, intro + "What should I call you?", List.of(List.of(
                    new Button("✅ " + truncate(current), "name:keep"),
                    new Button("✏️ Type a name", "name:type"))));
        } else {
            p.setAwaitingInput("name");
            profiles.save(p);
            bot.text(chatId, intro + "What should I call you? Type your name.");
        }
    }

    public void onNameChoice(long chatId, String choice, String telegramName) {
        Optional<UserProfile> maybe = profiles.findById(chatId);
        if (maybe.isEmpty() || maybe.get().getOnboardingStep() == null || maybe.get().getOnboardingStep() != -1) {
            return; // stale button
        }
        UserProfile p = maybe.get();
        if ("type".equals(choice)) {
            p.setAwaitingInput("name");
            profiles.save(p);
            bot.text(chatId, "Type the name you'd like to use:");
            return;
        }
        if (p.getDisplayName() == null || p.getDisplayName().isBlank()) {
            p.setDisplayName(truncate(telegramName));
            profiles.save(p);
        }
        sendRoleQuestion(p);
    }

    /** /name Priya */
    public void rename(long chatId, String name) {
        Optional<UserProfile> maybe = profiles.findById(chatId);
        if (maybe.isEmpty()) {
            bot.text(chatId, "Send /start to create your profile first.");
            return;
        }
        if (name == null || name.isBlank()) {
            bot.text(chatId, "Usage: /name Your Name");
            return;
        }
        UserProfile p = maybe.get();
        p.setDisplayName(truncate(name.trim()));
        profiles.save(p);
        bot.text(chatId, "Saved. I'll call you " + p.getDisplayName() + ".");
    }

    private void sendRoleQuestion(UserProfile p) {
        List<List<Button>> rows = new ArrayList<>();
        List<Button> row = new ArrayList<>();
        for (Role r : Role.values()) {
            row.add(new Button(r.label(), "role:" + r.name()));
            if (row.size() == 2) {
                rows.add(row);
                row = new ArrayList<>();
            }
        }
        if (!row.isEmpty()) {
            rows.add(row);
        }
        bot.buttons(p.getChatId(), "Nice to meet you, " + p.getDisplayName() + "! What role are you preparing for?", rows);
    }

    public void onRoleChosen(long chatId, String roleName) {
        Optional<UserProfile> maybe = profiles.findById(chatId);
        if (maybe.isEmpty() || maybe.get().getOnboardingStep() == null) {
            return; // stale button
        }
        UserProfile p = maybe.get();
        p.setRole(Role.valueOf(roleName));
        p.setOnboardingStep(0);
        profiles.save(p);
        sendStep(p);
    }

    public void onStepAnswer(long chatId, int stepIndex, String value) {
        Optional<UserProfile> maybe = profiles.findById(chatId);
        if (maybe.isEmpty() || maybe.get().getOnboardingStep() == null
                || maybe.get().getOnboardingStep() != stepIndex) {
            return; // stale or duplicate tap
        }
        UserProfile p = maybe.get();
        Step step = OnboardingFlow.steps(p.roleEnum()).get(stepIndex);

        switch (value) {
            case "skip" -> advance(p);
            case "other" -> {
                p.setAwaitingInput("ob:" + stepIndex);
                profiles.save(p);
                bot.text(chatId, "Type it (for example: Svelte, Flask, Oracle DB):");
            }
            default -> {
                if (step.isLevel()) {
                    p.setLevel(value);
                } else {
                    StackCatalog.bySlug(value).ifPresent(t -> upsert(chatId, t.slug(), t.label(), t.category(), 1));
                }
                advance(p);
            }
        }
    }

    /** @return true if the text was consumed as an onboarding answer */
    public boolean onTypedInput(long chatId, String text) {
        Optional<UserProfile> maybe = profiles.findById(chatId);
        if (maybe.isEmpty() || maybe.get().getAwaitingInput() == null) {
            return false;
        }
        UserProfile p = maybe.get();
        if ("name".equals(p.getAwaitingInput())) {
            String name = text.trim();
            if (name.isEmpty() || name.startsWith("/")) {
                bot.text(chatId, "Type your name (letters, max " + MAX_NAME_LENGTH + " characters).");
                return true;
            }
            p.setDisplayName(truncate(name));
            p.setAwaitingInput(null);
            profiles.save(p);
            sendRoleQuestion(p);
            return true;
        }
        if (!p.getAwaitingInput().startsWith("ob:")) {
            return false;
        }
        int stepIndex = Integer.parseInt(p.getAwaitingInput().substring(3));
        Step step = OnboardingFlow.steps(p.roleEnum()).get(stepIndex);
        var topic = normalizer.normalize(text, step.category());
        if (topic.isEmpty()) {
            bot.text(chatId, "I didn't recognise that as a technology. Try again, or tap Skip.");
            return true;
        }
        upsert(chatId, topic.get().slug(), topic.get().label(), topic.get().category(), 1);
        p.setAwaitingInput(null);
        advance(p);
        return true;
    }

    private void advance(UserProfile p) {
        List<Step> steps = OnboardingFlow.steps(p.roleEnum());
        int next = p.getOnboardingStep() + 1;
        p.setAwaitingInput(null);
        if (next >= steps.size()) {
            p.setOnboardingStep(null);
            if (p.getLevel() == null) {
                p.setLevel("3-5");
            }
            profiles.save(p);
            bot.text(p.getChatId(), "✅ Saved!\n\n" + profileText(p.getChatId())
                    + "\n\nSend /interview to start. Add more tech any time: /stack add kafka secondary");
            return;
        }
        p.setOnboardingStep(next);
        profiles.save(p);
        sendStep(p);
    }

    private void sendStep(UserProfile p) {
        int index = p.getOnboardingStep();
        Step step = OnboardingFlow.steps(p.roleEnum()).get(index);
        List<Button> options = step.options().stream()
                .map(o -> new Button(step.isLevel() ? o + " yrs" : StackCatalog.bySlug(o).map(StackCatalog.Tech::label).orElse(o),
                        "ob:" + index + ":" + o))
                .toList();
        List<List<Button>> rows = new ArrayList<>();
        for (int i = 0; i < options.size(); i += 3) {
            rows.add(options.subList(i, Math.min(i + 3, options.size())));
        }
        if (!step.isLevel()) {
            rows.add(List.of(new Button("Other…", "ob:" + index + ":other"), new Button("Skip", "ob:" + index + ":skip")));
        }
        bot.buttons(p.getChatId(), step.prompt(), rows);
    }

    // ------------------------------------------------------------------ /stack, /level

    public void stackCommand(long chatId, String args) {
        if (args == null || args.isBlank()) {
            bot.text(chatId, profileText(chatId) + """


                    Change your stack:
                    /stack add kafka secondary
                    /stack add angular tertiary
                    /stack primary react
                    /stack remove vue""");
            return;
        }
        String[] parts = args.trim().split("\\s+");
        String action = parts[0].toLowerCase(Locale.ROOT);
        List<String> rest = new ArrayList<>(List.of(parts).subList(1, parts.length));

        switch (action) {
            case "add" -> {
                int tier = 2;
                if (!rest.isEmpty()) {
                    Integer t = parseTier(rest.get(rest.size() - 1));
                    if (t != null) {
                        tier = t;
                        rest.remove(rest.size() - 1);
                    }
                }
                addByName(chatId, String.join(" ", rest), tier);
            }
            case "remove", "delete" -> removeByName(chatId, String.join(" ", rest));
            case "primary", "secondary", "tertiary" -> setTier(chatId, String.join(" ", rest), parseTier(action));
            default -> bot.text(chatId, "Usage: /stack add <tech> [primary|secondary|tertiary], /stack remove <tech>, /stack primary <tech>");
        }
    }

    private void addByName(long chatId, String name, int tier) {
        if (!ensureProfile(chatId)) {
            return;
        }
        var topic = normalizer.normalize(name, null);
        if (topic.isEmpty()) {
            bot.text(chatId, "I couldn't recognise \"" + name + "\" as a technology.");
            return;
        }
        var t = topic.get();
        if (!t.category().stackBased()) {
            bot.text(chatId, t.label() + " is a whole category, not a stack item. Use /focus " + t.slug() + " to practise it.");
            return;
        }
        upsert(chatId, t.slug(), t.label(), t.category(), tier);
        bot.text(chatId, "Added " + t.label() + " (" + t.category().label() + ") as " + StackItem.tierLabel(tier) + ".");
    }

    private void removeByName(long chatId, String name) {
        findItem(chatId, name).ifPresentOrElse(item -> {
            stack.delete(item);
            bot.text(chatId, "Removed " + item.getDisplayName() + ".");
        }, () -> bot.text(chatId, "\"" + name + "\" isn't in your stack. Send /stack to see it."));
    }

    private void setTier(long chatId, String name, int tier) {
        findItem(chatId, name).ifPresentOrElse(item -> {
            item.setTier(tier);
            stack.save(item);
            bot.text(chatId, item.getDisplayName() + " is now " + StackItem.tierLabel(tier) + ".");
        }, () -> bot.text(chatId, "\"" + name + "\" isn't in your stack. Add it with /stack add " + name));
    }

    public void setLevel(long chatId, String level) {
        if (!ensureProfile(chatId)) {
            return;
        }
        String v = level == null ? "" : level.trim().replace("yrs", "").replace("years", "").trim();
        if (!OnboardingFlow.LEVELS.contains(v)) {
            bot.text(chatId, "Use one of: /level 0-2, /level 3-5, /level 5-8, /level 8+");
            return;
        }
        UserProfile p = profiles.findById(chatId).orElseThrow();
        p.setLevel(v);
        profiles.save(p);
        bot.text(chatId, "Level set to " + v + " years. Questions and grading will adjust.");
    }

    public String profileText(long chatId) {
        Optional<UserProfile> maybe = profiles.findById(chatId);
        if (maybe.isEmpty() || maybe.get().getRole() == null) {
            return "No profile yet. Send /setup.";
        }
        UserProfile p = maybe.get();
        String items = stackOf(chatId).stream()
                .map(s -> "• " + s.getDisplayName() + " · " + Category.fromSlug(s.getCategory()).map(Category::label).orElse(s.getCategory())
                        + " · " + StackItem.tierLabel(s.getTier()))
                .collect(Collectors.joining("\n"));
        String mix = p.roleEnum().mix().entrySet().stream()
                .sorted((a, b) -> b.getValue() - a.getValue())
                .map(e -> e.getKey().label() + " " + e.getValue() + "%")
                .collect(Collectors.joining(", "));
        return "👤 " + (p.getDisplayName() == null ? "" : p.getDisplayName() + " · ") + p.roleEnum().label()
                + " · " + (p.getLevel() == null ? "?" : p.getLevel()) + " yrs\n"
                + "ID: " + p.getUserId() + "\n\n"
                + (items.isBlank() ? "• (no stack yet)" : items) + "\n\nInterview mix: " + mix;
    }

    // ------------------------------------------------------------------ account lifecycle

    public void confirmDelete(long chatId) {
        if (profiles.findById(chatId).isEmpty()) {
            bot.text(chatId, "There's no data stored for you.");
            return;
        }
        bot.buttons(chatId, "This permanently deletes your profile, stack, interview history, scores and questions you asked. "
                + "Questions you helped generate stay, because they're shared. Continue?",
                List.of(List.of(new Button("🗑 Yes, delete everything", "del:yes"), new Button("Cancel", "del:no"))));
    }

    public void onDeleteChoice(long chatId, String choice) {
        if (!"yes".equals(choice)) {
            bot.text(chatId, "Cancelled. Nothing was deleted.");
            return;
        }
        deleteAll(chatId);
        bot.text(chatId, "Done. All your data has been deleted. Send /start if you ever want to come back.");
    }

    /** Removes everything stored for a user. Generated questions are kept (shared by everyone). */
    @Transactional
    public void deleteAll(long chatId) {
        agentTraces.deleteByChatId(chatId);
        coachReports.deleteByChatId(chatId);
        reminders.deleteByChatId(chatId);
        attempts.deleteByChatId(chatId);
        sessions.deleteByChatId(chatId);
        tutor.deleteByChatId(chatId);
        stack.deleteByChatId(chatId);
        profiles.deleteById(chatId);
        log.info("Deleted all data for chat {}", chatId);
    }

    /** Telegram told us the user blocked or unblocked the bot. */
    public void setActive(long chatId, boolean active) {
        profiles.findById(chatId).ifPresent(p -> {
            if (active) {
                p.markActive();
            } else {
                p.markInactive();
            }
            profiles.save(p);
            log.info("Chat {} is now {}", chatId, active ? "active" : "inactive (blocked the bot)");
        });
    }

    /** Daily at 03:30 server time: delete users who have blocked the bot for 90+ days. */
    @Scheduled(cron = "0 30 3 * * *")
    public void purgeInactive() {
        List<UserProfile> stale = profiles.findByActiveFalseAndInactiveSinceBefore(Instant.now().minus(INACTIVE_RETENTION));
        stale.forEach(p -> deleteAll(p.getChatId()));
        if (!stale.isEmpty()) {
            log.info("Purged {} inactive users", stale.size());
        }
    }

    // ------------------------------------------------------------------ helpers

    private static String truncate(String name) {
        if (name == null) {
            return null;
        }
        String n = name.trim();
        return n.length() > MAX_NAME_LENGTH ? n.substring(0, MAX_NAME_LENGTH) : n;
    }

    private boolean ensureProfile(long chatId) {
        if (find(chatId).map(UserProfile::isOnboarded).orElse(false)) {
            return true;
        }
        bot.text(chatId, "Set up your profile first: /setup");
        return false;
    }

    private void upsert(long chatId, String slug, String label, Category category, int tier) {
        StackItem item = stack.findByChatIdAndTopic(chatId, slug)
                .orElseGet(() -> new StackItem(chatId, slug, label, category, tier));
        item.setTier(tier);
        stack.save(item);
    }

    private Optional<StackItem> findItem(long chatId, String name) {
        if (name == null || name.isBlank()) {
            return Optional.empty();
        }
        String slug = StackCatalog.match(name).map(StackCatalog.Tech::slug).orElse(StackCatalog.slugify(name));
        return stack.findByChatIdAndTopic(chatId, slug);
    }

    private static Integer parseTier(String word) {
        return switch (word.toLowerCase(Locale.ROOT)) {
            case "primary", "1" -> 1;
            case "secondary", "2" -> 2;
            case "tertiary", "3" -> 3;
            case "other", "4" -> 4;
            default -> null;
        };
    }
}
