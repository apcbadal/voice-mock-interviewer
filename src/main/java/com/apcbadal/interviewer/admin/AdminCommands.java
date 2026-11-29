package com.apcbadal.interviewer.admin;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;

import com.apcbadal.interviewer.bot.BotMessenger;
import com.apcbadal.interviewer.config.InterviewerProperties;
import com.apcbadal.interviewer.evals.EvalModel.EvalRun;
import com.apcbadal.interviewer.evals.EvalService;
import com.apcbadal.interviewer.evals.EvalStore;
import com.apcbadal.interviewer.evals.GoldenService;
import com.apcbadal.interviewer.prompt.PromptStore;
import com.apcbadal.interviewer.prompt.PromptValidator;
import com.apcbadal.interviewer.prompt.PromptVersion;
import com.apcbadal.interviewer.reminders.ReminderEvalService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;

/**
 * Admin-only Telegram commands for the golden set, evals and prompt versions. Chats not listed in
 * TELEGRAM_ADMIN_CHAT_IDS never see these: the commands answer "Unknown command" for them.
 *
 * Changing the grader prompt: /prompt sends the live version as a JSON file; edit it and send the file
 * back. It is checked, saved as a candidate, evaluated automatically, and goes live with /promote.
 */
@Service
public class AdminCommands {

    private static final Logger log = LoggerFactory.getLogger(AdminCommands.class);
    private static final long MAX_UPLOAD_BYTES = 200_000;
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("d MMM HH:mm").withZone(ZoneId.of("Asia/Kolkata"));

    private final Set<Long> admins;
    private final BotMessenger bot;
    private final GoldenService golden;
    private final EvalService evals;
    private final EvalStore evalStore;
    private final PromptStore prompts;
    private final ReminderEvalService reminderEvals;
    private final Path workDir;
    private final ObjectMapper json = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);
    private final PromptValidator validator = new PromptValidator(json);

    public AdminCommands(InterviewerProperties props, BotMessenger bot, GoldenService golden, EvalService evals,
                         EvalStore evalStore, PromptStore prompts, ReminderEvalService reminderEvals,
                         @Qualifier("workDir") Path workDir) {
        this.reminderEvals = reminderEvals;
        this.admins = props.bot().adminChatIdSet();
        this.bot = bot;
        this.golden = golden;
        this.evals = evals;
        this.evalStore = evalStore;
        this.prompts = prompts;
        this.workDir = workDir;
    }

    public boolean isAdmin(long chatId) {
        return admins.contains(chatId);
    }

    /** Returns false when this isn't an admin command for this chat, so the caller can reply "Unknown command". */
    public boolean handle(long chatId, String command, String arg) {
        if (!isAdmin(chatId)) {
            return false;
        }
        switch (command) {
            case "/admin" -> help(chatId);
            case "/golden" -> golden.start(chatId);
            case "/eval" -> eval(chatId, arg);
            case "/evals" -> recentRuns(chatId);
            case "/prompts" -> listPrompts(chatId);
            case "/prompt" -> exportPrompt(chatId, arg);
            case "/promote" -> promote(chatId, arg);
            case "/evalreminders" -> bot.text(chatId, reminderEvals.start(chatId));
            default -> {
                return false;
            }
        }
        return true;
    }

    public void eval(long chatId, String arg) {
        Integer version = null;
        if (arg != null && !arg.isBlank()) {
            version = parseVersion(arg);
            if (version == null) {
                bot.text(chatId, "Usage: /eval or /eval 3");
                return;
            }
        }
        bot.text(chatId, evals.start(version, String.valueOf(chatId)));
    }

    private void help(long chatId) {
        bot.text(chatId, """
                Admin commands

                /golden  score golden answers (reply with 4 numbers)
                /eval [v]  check the grader against your scores (live version by default)
                /evals  recent eval runs
                /prompts  grader prompt versions
                /prompt [v]  get a version as a JSON file to edit
                /promote v [force]  make a version live
                /evalreminders  check plain-language reminders (English + Hinglish); 95% switches them on for everyone

                To change the grader prompt: /prompt, edit the file, send it back here. \
                It is checked and saved as a candidate, evaluated automatically, and goes live only when you /promote it.
                Under feedback for your own answers, "⚖️ Add to golden set" adds that real answer to the set.""");
    }

    private void recentRuns(long chatId) {
        List<EvalRun> runs = evalStore.recentRuns(10);
        if (runs.isEmpty()) {
            bot.text(chatId, "No eval runs yet. Send /eval to run one.");
            return;
        }
        StringBuilder sb = new StringBuilder("Recent eval runs\n\n");
        for (EvalRun r : runs) {
            sb.append("#").append(r.id()).append(" · v").append(r.promptVersion()).append(" · ").append(r.status())
                    .append(" · ").append(DAY.format(r.startedAt())).append(overallMae(r)).append("\n");
        }
        if (evals.isRunning()) {
            sb.append("\nAn eval is running now.");
        }
        bot.text(chatId, sb.toString());
    }

    private void listPrompts(long chatId) {
        StringBuilder sb = new StringBuilder("Grader prompt versions\n\n");
        for (PromptVersion v : prompts.list(PromptVersion.GRADER)) {
            sb.append(v.label()).append(" · ").append(v.status());
            Optional<EvalRun> last = evalStore.latestRun(v.id());
            sb.append(last.map(r -> " · eval " + r.status() + overallMae(r)).orElse(" · not evaluated"));
            sb.append(" · ").append(DAY.format(v.createdAt()));
            if (v.notes() != null && !v.notes().isBlank()) {
                sb.append("\n   ").append(v.notes());
            }
            sb.append("\n");
        }
        sb.append("\n/prompt v sends a version as a file.");
        bot.text(chatId, sb.toString());
    }

    private void exportPrompt(long chatId, String arg) {
        PromptVersion v;
        if (arg == null || arg.isBlank()) {
            v = prompts.active(PromptVersion.GRADER);
        } else {
            Integer n = parseVersion(arg);
            v = n == null ? null : prompts.find(PromptVersion.GRADER, n).orElse(null);
            if (v == null) {
                bot.text(chatId, "There is no grader prompt " + arg + ". Send /prompts to see the versions.");
                return;
            }
        }
        Path file = workDir.resolve("grader-" + v.label() + ".json");
        try {
            Map<String, Object> doc = new LinkedHashMap<>();
            doc.put("name", v.name());
            doc.put("version", v.version());
            doc.put("notes", v.notes() == null ? "" : v.notes());
            doc.put("system", v.systemPrompt());
            doc.put("examples", json.readTree(v.examplesJson()));
            doc.put("schema", json.readTree(v.schemaJson()));
            Files.writeString(file, json.writeValueAsString(doc), StandardCharsets.UTF_8);
            bot.document(chatId, file, "Grader " + v.label() + " (" + v.status() + "). Edit system, examples or "
                    + "schema, change notes to say what you changed, and send the file back to save it as a new version.");
        } catch (Exception e) {
            log.error("Prompt export failed", e);
            bot.text(chatId, "Couldn't export the prompt: " + e.getMessage());
        } finally {
            BotMessenger.deleteQuietly(file);
        }
    }

    private void promote(long chatId, String arg) {
        String[] parts = arg == null ? new String[0] : arg.trim().split("\\s+");
        Integer version = parts.length == 0 ? null : parseVersion(parts[0]);
        if (version == null) {
            bot.text(chatId, "Usage: /promote 3, or /promote 3 force to skip the eval check.");
            return;
        }
        boolean force = parts.length > 1 && "force".equalsIgnoreCase(parts[1]);
        bot.text(chatId, evals.promote(version, force));
    }

    /** A JSON file sent to the bot: a new grader prompt version. */
    public void onDocument(long chatId, String fileId, String fileName, Long fileSize) {
        if (!isAdmin(chatId)) {
            bot.text(chatId, "Send your answers as voice notes or text, not files.");
            return;
        }
        if (fileName == null || !fileName.toLowerCase().endsWith(".json")) {
            bot.text(chatId, "To change the grader prompt, send the .json file you got from /prompt.");
            return;
        }
        if (fileSize != null && fileSize > MAX_UPLOAD_BYTES) {
            bot.text(chatId, "That file is too large for a prompt (limit 200 KB).");
            return;
        }
        Path file = null;
        try {
            file = bot.download(fileId, ".json");
            JsonNode doc = json.readTree(Files.readString(file, StandardCharsets.UTF_8));
            String system = doc.path("system").asText(null);
            String examples = doc.has("examples") ? json.writeValueAsString(doc.get("examples")) : null;
            String schema = doc.has("schema") ? json.writeValueAsString(doc.get("schema")) : null;
            String notes = doc.path("notes").asText("");

            List<String> problems = validator.validateGrader(system, examples, schema);
            if (!problems.isEmpty()) {
                bot.text(chatId, "Not saved. Fix these and send the file again:\n• " + String.join("\n• ", problems));
                return;
            }
            PromptVersion live = prompts.active(PromptVersion.GRADER);
            if (system.equals(live.systemPrompt())
                    && json.readTree(examples).equals(json.readTree(live.examplesJson()))
                    && json.readTree(schema).equals(json.readTree(live.schemaJson()))) {
                bot.text(chatId, "That's the same as live " + live.label() + ", so nothing was saved.");
                return;
            }
            PromptVersion saved = prompts.addCandidate(PromptVersion.GRADER, system, examples, schema, notes, chatId);
            bot.text(chatId, "Saved as candidate " + saved.label() + ". It is not live yet.");
            bot.text(chatId, evals.start(saved.version(), "upload"));
        } catch (Exception e) {
            log.warn("Prompt upload failed", e);
            bot.text(chatId, "Couldn't read that file as JSON: " + e.getMessage());
        } finally {
            BotMessenger.deleteQuietly(file);
        }
    }

    private String overallMae(EvalRun r) {
        try {
            JsonNode metrics = r.metricsJson() == null ? null : json.readTree(r.metricsJson());
            if (metrics != null && "reminders".equals(metrics.path("kind").asText())) {
                return " · reminders " + metrics.path("correct").asInt() + "/" + metrics.path("total").asInt();
            }
            JsonNode mae = metrics == null ? null : metrics.path("overall").path("mae");
            return mae != null && mae.isNumber() ? " · overall MAE " + String.format("%.2f", mae.asDouble()) : "";
        } catch (Exception e) {
            return "";
        }
    }

    private static Integer parseVersion(String s) {
        try {
            return Integer.parseInt(s.trim().replaceFirst("^[vV]", ""));
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
