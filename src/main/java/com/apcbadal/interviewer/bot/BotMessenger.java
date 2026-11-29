package com.apcbadal.interviewer.bot;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.telegram.telegrambots.meta.api.methods.AnswerCallbackQuery;
import org.telegram.telegrambots.meta.api.methods.GetFile;
import org.telegram.telegrambots.meta.api.methods.commands.SetMyCommands;
import org.telegram.telegrambots.meta.api.methods.send.SendDocument;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import org.telegram.telegrambots.meta.api.methods.send.SendVoice;
import org.telegram.telegrambots.meta.api.objects.File;
import org.telegram.telegrambots.meta.api.objects.InputFile;
import org.telegram.telegrambots.meta.api.objects.commands.BotCommand;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.InlineKeyboardMarkup;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.buttons.InlineKeyboardButton;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.buttons.InlineKeyboardRow;
import org.telegram.telegrambots.meta.exceptions.TelegramApiException;
import org.telegram.telegrambots.meta.generics.TelegramClient;

import com.apcbadal.interviewer.tts.PiperTts;

/** All outbound Telegram calls go through here. Plain text only (no parse mode) to avoid escaping bugs. */
@Component
public class BotMessenger {

    private static final Logger log = LoggerFactory.getLogger(BotMessenger.class);
    private static final int TELEGRAM_TEXT_LIMIT = 4000;

    /** An inline button; {@code data} is sent back as callback data (max 64 bytes). */
    public record Button(String text, String data) {
    }

    private final TelegramClient telegram;
    private final PiperTts tts;
    private final Path workDir;

    public BotMessenger(TelegramClient telegram, PiperTts tts, @Qualifier("workDir") Path workDir) {
        this.telegram = telegram;
        this.tts = tts;
        this.workDir = workDir;
    }

    /** Fills the "/" command menu in Telegram for every user. */
    @EventListener(ApplicationReadyEvent.class)
    public void registerCommands() {
        List<BotCommand> commands = List.of(
                cmd("interview", "Start a mock interview"),
                cmd("focus", "Interview on one topic, e.g. /focus system-design"),
                cmd("ask", "Ask the AI any question"),
                cmd("profile", "Your role, level and stack"),
                cmd("stack", "Add or change technologies"),
                cmd("level", "Set years of experience"),
                cmd("topics", "Categories you can practise"),
                cmd("stats", "Your scores by topic"),
                cmd("why", "Why the interviewer chose the last question"),
                cmd("report", "Your weekly weak-areas report (/report off to stop)"),
                cmd("reminders", "Practice reminders: mode, quiet hours, time zone"),
                cmd("skip", "Skip the current question"),
                cmd("stop", "End the interview with a summary"),
                cmd("name", "Change the name I call you"),
                cmd("setup", "Redo your profile"),
                cmd("deleteme", "Delete all your data"),
                cmd("help", "How it works"));
        try {
            telegram.execute(SetMyCommands.builder().commands(commands).build());
        } catch (Exception e) {
            log.warn("Could not register bot commands: {}", e.getMessage());
        }
    }

    private static BotCommand cmd(String command, String description) {
        return BotCommand.builder().command(command).description(description).build();
    }

    public void text(long chatId, String text) {
        send(chatId, text, null);
    }

    public void buttons(long chatId, String text, List<List<Button>> rows) {
        send(chatId, text, keyboard(rows));
    }

    /** Sends the text with optional buttons, then (if TTS is on) the same text as a voice note. */
    public void textAndVoice(long chatId, String header, String spokenText, List<List<Button>> rows) {
        send(chatId, header.isBlank() ? spokenText : header + "\n\n" + spokenText, rows == null ? null : keyboard(rows));
        tts.synthesize(spokenText).ifPresent(ogg -> {
            try {
                telegram.execute(SendVoice.builder()
                        .chatId(String.valueOf(chatId))
                        .voice(new InputFile(ogg.toFile()))
                        .build());
            } catch (TelegramApiException e) {
                log.warn("sendVoice failed: {}", e.getMessage());
            } finally {
                deleteQuietly(ogg);
            }
        });
    }

    /** Sends a file, e.g. a prompt version as JSON. */
    public void document(long chatId, Path file, String caption) {
        try {
            telegram.execute(SendDocument.builder()
                    .chatId(String.valueOf(chatId))
                    .document(new InputFile(file.toFile()))
                    .caption(caption.length() > 1000 ? caption.substring(0, 1000) : caption)
                    .build());
        } catch (TelegramApiException e) {
            log.error("sendDocument failed for chat {}: {}", chatId, e.getMessage());
            text(chatId, "Couldn't send the file: " + e.getMessage());
        }
    }

    public void answerCallback(String callbackId, String toast) {
        try {
            var builder = AnswerCallbackQuery.builder().callbackQueryId(callbackId);
            if (toast != null) {
                builder.text(toast);
            }
            telegram.execute(builder.build());
        } catch (TelegramApiException e) {
            log.debug("answerCallbackQuery failed: {}", e.getMessage());
        }
    }

    /** Downloads a Telegram file (voice note) into the work dir. Caller deletes it. */
    public Path download(String fileId) throws TelegramApiException {
        return download(fileId, ".oga");
    }

    /** Downloads any Telegram file into the work dir with the given suffix. Caller deletes it. */
    public Path download(String fileId, String suffix) throws TelegramApiException {
        File meta = telegram.execute(GetFile.builder().fileId(fileId).build());
        java.io.File tmp = telegram.downloadFile(meta);
        try {
            Path target = workDir.resolve(UUID.randomUUID() + suffix);
            Files.move(tmp.toPath(), target, StandardCopyOption.REPLACE_EXISTING);
            return target;
        } catch (Exception e) {
            return tmp.toPath();
        }
    }

    private void send(long chatId, String text, InlineKeyboardMarkup markup) {
        String safe = text.length() > TELEGRAM_TEXT_LIMIT ? text.substring(0, TELEGRAM_TEXT_LIMIT) + "…" : text;
        try {
            var builder = SendMessage.builder().chatId(String.valueOf(chatId)).text(safe);
            if (markup != null) {
                builder.replyMarkup(markup);
            }
            telegram.execute(builder.build());
        } catch (TelegramApiException e) {
            log.error("sendMessage failed for chat {}: {}", chatId, e.getMessage());
        }
    }

    private static InlineKeyboardMarkup keyboard(List<List<Button>> rows) {
        List<InlineKeyboardRow> keyboard = rows.stream()
                .map(r -> new InlineKeyboardRow(r.stream()
                        .map(b -> InlineKeyboardButton.builder().text(b.text()).callbackData(b.data()).build())
                        .toList()))
                .toList();
        return InlineKeyboardMarkup.builder().keyboard(keyboard).build();
    }

    public static void deleteQuietly(Path path) {
        if (path == null) {
            return;
        }
        try {
            Files.deleteIfExists(path);
        } catch (Exception ignored) {
            // best effort
        }
    }
}
