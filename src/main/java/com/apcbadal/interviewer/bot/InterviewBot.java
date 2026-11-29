package com.apcbadal.interviewer.bot;

import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.locks.ReentrantLock;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.telegram.telegrambots.longpolling.interfaces.LongPollingUpdateConsumer;
import org.telegram.telegrambots.longpolling.starter.SpringLongPollingBot;
import org.telegram.telegrambots.meta.api.objects.CallbackQuery;
import org.telegram.telegrambots.meta.api.objects.Update;
import org.telegram.telegrambots.meta.api.objects.message.Message;

import com.apcbadal.interviewer.admin.AdminCommands;
import com.apcbadal.interviewer.coach.CoachService;
import com.apcbadal.interviewer.config.InterviewerProperties;
import com.apcbadal.interviewer.domain.UserProfile;
import com.apcbadal.interviewer.evals.GoldenService;
import com.apcbadal.interviewer.interview.InterviewService;
import com.apcbadal.interviewer.profile.ProfileService;
import com.apcbadal.interviewer.reminders.ReminderService;
import com.apcbadal.interviewer.tutor.TutorService;

import jakarta.annotation.PreDestroy;

/**
 * Long-polling bot: no inbound port is needed on the server.
 * Updates from different users run in parallel; updates from the same user run one at a time.
 */
@Component
public class InterviewBot implements SpringLongPollingBot, LongPollingUpdateConsumer {

    private static final Logger log = LoggerFactory.getLogger(InterviewBot.class);

    private final InterviewerProperties props;
    private final Set<Long> allowedChats;
    private final InterviewService interviews;
    private final ProfileService profiles;
    private final TutorService tutor;
    private final BotMessenger messenger;
    private final AdminCommands admin;
    private final CoachService coach;
    private final GoldenService golden;
    private final ReminderService reminders;
    private final ExecutorService workers = Executors.newFixedThreadPool(4);
    private final ConcurrentHashMap<Long, ReentrantLock> chatLocks = new ConcurrentHashMap<>();

    public InterviewBot(InterviewerProperties props, InterviewService interviews, ProfileService profiles,
                        TutorService tutor, BotMessenger messenger, AdminCommands admin, GoldenService golden,
                        CoachService coach, ReminderService reminders) {
        this.coach = coach;
        this.reminders = reminders;
        this.props = props;
        this.allowedChats = props.bot().allowedChatIdSet();
        this.interviews = interviews;
        this.profiles = profiles;
        this.tutor = tutor;
        this.messenger = messenger;
        this.admin = admin;
        this.golden = golden;
        if (allowedChats.isEmpty()) {
            log.info("TELEGRAM_ALLOWED_CHAT_IDS is empty: bot is open to anyone, with a daily limit of {} answers.",
                    props.bot().dailyAnswerLimit());
        }
    }

    @Override
    public String getBotToken() {
        return props.bot().token();
    }

    @Override
    public LongPollingUpdateConsumer getUpdatesConsumer() {
        return this;
    }

    @Override
    public void consume(List<Update> updates) {
        for (Update update : updates) {
            Long chatId = chatIdOf(update);
            if (chatId == null) {
                continue;
            }
            workers.submit(() -> {
                ReentrantLock lock = chatLocks.computeIfAbsent(chatId, id -> new ReentrantLock());
                lock.lock();
                try {
                    handle(chatId, update);
                } catch (Exception e) {
                    log.error("Failed to handle update for chat {}", chatId, e);
                    messenger.text(chatId, "Unexpected error: " + e.getMessage());
                } finally {
                    lock.unlock();
                }
            });
        }
    }

    @PreDestroy
    void shutdown() {
        workers.shutdown();
    }

    private static Long chatIdOf(Update update) {
        if (update.hasMessage()) {
            return update.getMessage().getChatId();
        }
        if (update.hasCallbackQuery()) {
            return update.getCallbackQuery().getFrom().getId(); // private chats: user id == chat id
        }
        if (update.hasMyChatMember()) {
            return update.getMyChatMember().getChat().getId();
        }
        return null;
    }

    private void handle(long chatId, Update update) {
        if (update.hasMyChatMember()) {
            // "kicked" = the user blocked/stopped the bot; "member" = started or unblocked it again
            String status = update.getMyChatMember().getNewChatMember().getStatus();
            if ("kicked".equals(status) || "left".equals(status)) {
                profiles.setActive(chatId, false);
            } else if ("member".equals(status)) {
                profiles.setActive(chatId, true);
            }
            return;
        }
        if (!allowedChats.isEmpty() && !allowedChats.contains(chatId)) {
            if (update.hasMessage()) {
                messenger.text(chatId, "This is a private bot. Your chat ID is " + chatId + ".");
            }
            return;
        }
        if (update.hasCallbackQuery()) {
            handleCallback(chatId, update.getCallbackQuery());
            return;
        }
        Message message = update.getMessage();
        String name = message.getFrom() == null ? null : message.getFrom().getFirstName();

        if (message.hasVoice()) {
            interviews.onVoiceAnswer(chatId, message.getVoice().getFileId(), message.getVoice().getDuration());
        } else if (message.hasAudio()) {
            interviews.onVoiceAnswer(chatId, message.getAudio().getFileId(), message.getAudio().getDuration());
        } else if (message.hasDocument()) {
            var doc = message.getDocument();
            admin.onDocument(chatId, doc.getFileId(), doc.getFileName(), doc.getFileSize());
        } else if (message.hasText()) {
            handleText(chatId, name, message.getText().trim());
        }
    }

    private void handleCallback(long chatId, CallbackQuery callback) {
        messenger.answerCallback(callback.getId(), null);
        String data = callback.getData() == null ? "" : callback.getData();
        String name = callback.getFrom().getFirstName();

        if (data.startsWith("name:")) {
            profiles.onNameChoice(chatId, data.substring(5), name);
        } else if (data.startsWith("del:")) {
            profiles.onDeleteChoice(chatId, data.substring(4));
        } else if (data.startsWith("role:")) {
            profiles.onRoleChosen(chatId, data.substring(5));
        } else if (data.startsWith("ob:")) {
            String[] parts = data.split(":", 3);
            profiles.onStepAnswer(chatId, Integer.parseInt(parts[1]), parts[2]);
        } else if (data.equals("skip")) {
            interviews.skip(chatId);
        } else if (data.startsWith("cnt:")) {
            interviews.onCountChosen(chatId, data.substring(4));
        } else if (data.startsWith("model:")) {
            tutor.modelAnswer(chatId, Long.parseLong(data.substring(6)));
        } else if (data.startsWith("flag:")) {
            interviews.flag(chatId, Long.parseLong(data.substring(5)));
        } else if (data.equals("setup")) {
            profiles.startOnboarding(chatId, name);
        } else if (ReminderService.handles(data)) {
            reminders.onCallback(chatId, data);
        } else if (admin.isAdmin(chatId)) {
            if (data.startsWith("gold:")) {
                golden.addFromAttempt(chatId, Long.parseLong(data.substring(5)));
            } else if (data.equals("gskip")) {
                golden.skip(chatId);
            } else if (data.equals("gstop")) {
                golden.stop(chatId);
            } else if (data.equals("evalrun")) {
                admin.eval(chatId, null);
            }
        }
    }

    private void handleText(long chatId, String name, String text) {
        if (!text.startsWith("/")) {
            if (admin.isAdmin(chatId) && golden.onText(chatId, text)) {
                return;
            }
            if (interviews.onTypedCount(chatId, text) || profiles.onTypedInput(chatId, text)) {
                return;
            }
            // outside an interview question, reminder requests ("remind me weekdays at 9:30 pm") go to reminders
            if (!interviews.awaitingAnswer(chatId) && reminders.onText(chatId, text)) {
                return;
            }
            interviews.onTextAnswer(chatId, text);
            return;
        }
        String[] parts = text.split("\\s+", 2);
        String command = parts[0].toLowerCase();
        int at = command.indexOf('@'); // "/interview@MyBot" in groups
        if (at > 0) {
            command = command.substring(0, at);
        }
        String arg = parts.length > 1 ? parts[1].trim() : null;
        boolean onboarded = profiles.find(chatId).map(UserProfile::isOnboarded).orElse(false);

        switch (command) {
            case "/start" -> {
                if (onboarded) {
                    interviews.help(chatId);
                } else {
                    profiles.startOnboarding(chatId, name);
                }
            }
            case "/setup", "/role" -> profiles.startOnboarding(chatId, name);
            case "/help" -> interviews.help(chatId);
            case "/interview", "/focus" -> {
                if (!onboarded) {
                    profiles.startOnboarding(chatId, name);
                } else if ("/focus".equals(command) && arg == null) {
                    interviews.topics(chatId);
                } else {
                    interviews.startInterview(chatId, arg);
                }
            }
            case "/profile" -> messenger.text(chatId, profiles.profileText(chatId));
            case "/name" -> profiles.rename(chatId, arg);
            case "/ask" -> tutor.ask(chatId, arg);
            case "/deleteme" -> profiles.confirmDelete(chatId);
            case "/stack" -> profiles.stackCommand(chatId, arg);
            case "/level" -> profiles.setLevel(chatId, arg);
            case "/skip" -> interviews.skip(chatId);
            case "/stop" -> interviews.stop(chatId);
            case "/topics" -> interviews.topics(chatId);
            case "/stats" -> interviews.stats(chatId);
            case "/why" -> interviews.why(chatId);
            case "/report" -> coach.command(chatId, arg);
            case "/reminders", "/reminder" -> reminders.showSettings(chatId, null);
            default -> {
                if (!admin.handle(chatId, command, arg)) {
                    messenger.text(chatId, "Unknown command. Send /help.");
                }
            }
        }
    }
}
