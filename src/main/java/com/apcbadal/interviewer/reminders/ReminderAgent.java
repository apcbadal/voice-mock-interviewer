package com.apcbadal.interviewer.reminders;

import java.time.Duration;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.ai.model.tool.ToolExecutionResult;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.tool.method.MethodToolCallbackProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import com.apcbadal.interviewer.agent.InterviewerAgent;
import com.apcbadal.interviewer.config.InterviewerProperties;
import com.apcbadal.interviewer.prompt.PromptStore;
import com.apcbadal.interviewer.prompt.PromptVersion;

/**
 * Turns one plain-language message ("remind me weekdays at 9:30 pm", "is weekend reminder mat bhejna")
 * into {@link ReminderTools} calls. Uses the agent model (Groq gpt-oss-20b by default) at temperature 0.
 *
 * Prompt caching: the system prompt and the tool definitions never change between users, so they form
 * a fixed prefix that Groq caches automatically. Everything that changes (date, settings, schedule,
 * message) is in the user message after it.
 */
@Component
public class ReminderAgent {

    private static final Logger log = LoggerFactory.getLogger(ReminderAgent.class);
    public static final String PROMPT = "reminders";
    private static final DateTimeFormatter NOW = DateTimeFormatter.ofPattern("EEEE yyyy-MM-dd HH:mm", Locale.ENGLISH);

    /** What happened in one run. promptVersion is 0 when the prompt couldn't be loaded. */
    public record Run(int rounds, long millis, String error, int promptVersion) {
        public boolean failed() {
            return error != null;
        }
    }

    private final ChatModel model;
    private final InterviewerProperties.Agent props;
    private final PromptStore prompts;
    private final ToolCallingManager toolManager = ToolCallingManager.builder().build();

    @Autowired
    public ReminderAgent(InterviewerProperties props, PromptStore prompts) {
        this(InterviewerAgent.buildModel(props.agent()), props, prompts);
    }

    ReminderAgent(ChatModel model, InterviewerProperties props, PromptStore prompts) {
        this.model = model;
        this.props = props.agent();
        this.prompts = prompts;
    }

    public boolean enabled() {
        return props.apiKey() != null && !props.apiKey().isBlank();
    }

    public String modelName() {
        return props.model();
    }

    public PromptVersion prompt() {
        return prompts.active(PROMPT);
    }

    public Run run(String message, ReminderTools tools, ZonedDateTime now) {
        long start = System.currentTimeMillis();
        long deadline = start + Duration.ofSeconds(props.timeoutSeconds()).toMillis();
        int rounds = 0;
        int version = 0;
        String error = null;
        try {
            PromptVersion p = prompt();
            version = p.version();
            OpenAiChatOptions.Builder ob = OpenAiChatOptions.builder()
                    .model(props.model())
                    .temperature(0.0)
                    .toolCallbacks(MethodToolCallbackProvider.builder().toolObjects(tools).build().getToolCallbacks())
                    .internalToolExecutionEnabled(false);
            if (props.reasoningEffort() != null && !props.reasoningEffort().isBlank()) {
                ob.reasoningEffort(props.reasoningEffort());
            }
            OpenAiChatOptions options = ob.build();
            Prompt prompt = new Prompt(List.of(new SystemMessage(p.systemPrompt()),
                    new UserMessage(contextMessage(tools.settings(), now, tools, message))), options);
            while (rounds < props.maxRounds() && !tools.stopped()) {
                if (System.currentTimeMillis() > deadline) {
                    error = "timed out after " + props.timeoutSeconds() + " s";
                    break;
                }
                ChatResponse response = model.call(prompt);
                rounds++;
                if (response == null || !response.hasToolCalls()) {
                    break; // done: the model answered in text
                }
                ToolExecutionResult result = toolManager.executeToolCalls(prompt, response);
                List<Message> history = new ArrayList<>(result.conversationHistory());
                prompt = new Prompt(history, options);
            }
        } catch (Exception e) {
            error = e.getClass().getSimpleName() + ": " + shorten(e.getMessage());
            log.warn("Reminder agent failed: {}", error);
        }
        return new Run(rounds, System.currentTimeMillis() - start, error, version);
    }

    /** The dynamic part, after the cached prefix. */
    static String contextMessage(ReminderSettings s, ZonedDateTime now, ReminderTools tools, String message) {
        return "Now: " + NOW.format(now) + " (" + s.zone().getId() + ")\n"
                + "Reminder mode: " + s.mode() + "\n"
                + "Quiet hours: " + Times.hhmm(s.quiet().start()) + "-" + Times.hhmm(s.quiet().end()) + "\n"
                + "Current reminders: " + ScheduleFormatter.forModel(tools.working(), s.zone(), now.toInstant()) + "\n"
                + "\nMessage:\n<message>\n" + message.replace("</message>", "") + "\n</message>";
    }

    private static String shorten(String s) {
        if (s == null) {
            return "";
        }
        String one = s.replace('\n', ' ');
        return one.length() <= 300 ? one : one.substring(0, 300) + "…";
    }
}
