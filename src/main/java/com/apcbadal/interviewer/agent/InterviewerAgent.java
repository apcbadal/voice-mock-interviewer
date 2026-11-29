package com.apcbadal.interviewer.agent;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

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
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.openai.api.OpenAiApi;
import org.springframework.ai.tool.method.MethodToolCallbackProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.retry.support.RetryTemplate;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import com.apcbadal.interviewer.config.InterviewerProperties;
import com.apcbadal.interviewer.domain.Attempt;
import com.apcbadal.interviewer.embedding.EmbeddingClient;
import com.apcbadal.interviewer.generation.QuestionGenerator;
import com.apcbadal.interviewer.grading.Grade;
import com.apcbadal.interviewer.prompt.PromptStore;
import com.apcbadal.interviewer.repo.AttemptRepository;
import com.apcbadal.interviewer.repo.QuestionRepository;
import com.apcbadal.interviewer.repo.StackItemRepository;

/**
 * The interviewer agent. After each graded answer it decides the next step: a follow-up, a saved
 * question, or a newly generated one, and with that whether to go harder, easier or to a new topic.
 *
 * The tool loop is run here, not inside Spring AI, so it is bounded: at most {@code maxRounds} model
 * calls and {@code timeoutSeconds} in total. Any failure (rate limit, timeout, no valid decision)
 * returns empty and the caller uses the rule-based picker, so an interview never stalls on the agent.
 */
@Component
public class InterviewerAgent {

    private static final Logger log = LoggerFactory.getLogger(InterviewerAgent.class);

    public static final String PROMPT = "interviewer";

    /** Built-in copy, used only if prompt_versions has no active "interviewer" row (seeded by V10). */
    static final String SYSTEM_PROMPT = """
            You are the interviewer running a spoken mock interview. The candidate's last answer has just been \
            graded. Decide the next step by calling exactly one action tool: ask_follow_up, ask_question or \
            generate_question.

            How a good interviewer decides:
            - Follow up when the answer was decent (overall 5 or more) but left one gap worth probing, or to test \
            whether a strong answer is real understanding. Never follow up on a weak answer; move on instead.
            - Go one step harder after a strong main answer (7 or more), one step easier after a weak one \
            (4 or less), otherwise keep the level. Only the difficulties listed as allowed can be used.
            - Change topic after two questions in a row on the same topic, or once the candidate is clearly \
            strong in it. Spend more time on weak and never-practised topics, but keep the interview varied.
            - Prefer saved questions. Call find_similar_questions with what you want to ask before \
            generate_question, and only generate when nothing allowed is close.
            - Keep tool calls few: usually one or two reads, then the action.
            - noteToCandidate is optional, one friendly sentence, never mention scores you weren't given.
            If a tool says "Not allowed", read the reason and choose again.
            """;

    private final ChatModel model;
    private final String modelName;
    private final ToolCallingManager toolManager = ToolCallingManager.builder().build();
    private final InterviewerProperties.Agent props;
    private final int repeatMinDays;
    private final StackItemRepository stack;
    private final AttemptRepository attempts;
    private final QuestionRepository questions;
    private final QuestionGenerator generator;
    private final EmbeddingClient embeddings;
    private final AgentTraceStore traces;
    private final PromptStore prompts;

    @Autowired
    public InterviewerAgent(InterviewerProperties props, StackItemRepository stack, AttemptRepository attempts,
                            QuestionRepository questions, QuestionGenerator generator, EmbeddingClient embeddings,
                            AgentTraceStore traces, PromptStore prompts) {
        this(buildModel(props.agent()), props, stack, attempts, questions, generator, embeddings, traces, prompts);
    }

    /** For tests: any ChatModel, e.g. a scripted fake. */
    InterviewerAgent(ChatModel model, InterviewerProperties props, StackItemRepository stack,
                     AttemptRepository attempts, QuestionRepository questions, QuestionGenerator generator,
                     EmbeddingClient embeddings, AgentTraceStore traces, PromptStore prompts) {
        this.prompts = prompts;
        this.model = model;
        this.props = props.agent();
        this.modelName = props.agent().model();
        this.repeatMinDays = props.questions().repeatMinDays();
        this.stack = stack;
        this.attempts = attempts;
        this.questions = questions;
        this.generator = generator;
        this.embeddings = embeddings;
        this.traces = traces;
    }

    public boolean enabled() {
        return props.enabled() && props.apiKey() != null && !props.apiKey().isBlank();
    }

    public Optional<AgentDecision> decide(AgentContext ctx) {
        long start = System.currentTimeMillis();
        long deadline = start + Duration.ofSeconds(props.timeoutSeconds()).toMillis();
        InterviewTools tools = new InterviewTools(ctx, stack, attempts, questions, generator, embeddings, repeatMinDays);
        int rounds = 0;
        String error = null;
        try {
            OpenAiChatOptions.Builder ob = OpenAiChatOptions.builder()
                    .model(modelName)
                    .temperature(props.temperature())
                    .toolCallbacks(MethodToolCallbackProvider.builder().toolObjects(tools).build().getToolCallbacks())
                    .internalToolExecutionEnabled(false);
            if (props.reasoningEffort() != null && !props.reasoningEffort().isBlank()) {
                ob.reasoningEffort(props.reasoningEffort());
            }
            OpenAiChatOptions options = ob.build();

            Prompt prompt = new Prompt(List.of(new SystemMessage(systemPrompt()), new UserMessage(contextMessage(ctx))),
                    options);
            while (rounds < props.maxRounds() && tools.decision() == null) {
                if (System.currentTimeMillis() > deadline) {
                    error = "timed out after " + props.timeoutSeconds() + " s";
                    break;
                }
                ChatResponse response = model.call(prompt);
                rounds++;
                if (response != null && response.hasToolCalls()) {
                    ToolExecutionResult result = toolManager.executeToolCalls(prompt, response);
                    prompt = new Prompt(result.conversationHistory(), options);
                } else {
                    // answered in text instead of acting: nudge once per round
                    List<Message> history = new ArrayList<>(prompt.getInstructions());
                    if (response != null && response.getResult() != null) {
                        history.add(response.getResult().getOutput());
                    }
                    history.add(new UserMessage("Decide now by calling exactly one of ask_follow_up, ask_question "
                            + "or generate_question."));
                    prompt = new Prompt(history, options);
                }
            }
            if (tools.decision() == null && error == null) {
                error = "no valid decision after " + rounds + " model calls";
            }
        } catch (Exception e) {
            error = e.getClass().getSimpleName() + ": " + shorten(e.getMessage());
        }

        long millis = System.currentTimeMillis() - start;
        AgentDecision d = tools.decision();
        if (d == null) {
            log.warn("Interviewer agent fell back to rules for chat {}: {}", ctx.chatId(), error);
            traces.save(ctx.chatId(), ctx.sessionId(), ctx.attemptId(), modelName, "fallback", null,
                    tools.trace(), rounds, millis, error);
            return Optional.empty();
        }
        traces.save(ctx.chatId(), ctx.sessionId(), ctx.attemptId(), modelName, d.kind().name().toLowerCase(),
                describe(d), tools.trace(), rounds, millis, null);
        log.info("Interviewer agent chose {} for chat {} in {} calls, {} ms", d.kind(), ctx.chatId(), rounds, millis);
        return Optional.of(d);
    }

    private String systemPrompt() {
        try {
            return prompts.active(PROMPT).systemPrompt();
        } catch (RuntimeException e) {
            return SYSTEM_PROMPT;
        }
    }

    /** The short situation report the agent starts from; everything else it fetches with tools. */
    static String contextMessage(AgentContext ctx) {
        Grade g = ctx.grade();
        StringBuilder sb = new StringBuilder();
        sb.append("Interview progress: question ").append(ctx.questionsAsked()).append(" of ")
                .append(ctx.totalQuestions()).append(".\n");
        if (ctx.focusTopic() != null) {
            sb.append("The candidate chose to focus on the topic ").append(ctx.focusTopic()).append(".\n");
        } else if (ctx.focusCategory() != null) {
            sb.append("The candidate chose to focus on the category ").append(ctx.focusCategory()).append(".\n");
        }
        sb.append("Current difficulty: ").append(ctx.currentDifficulty())
                .append(". Allowed for the next question: ").append(AgentRules.allowedDifficulties(ctx)).append(".\n");
        sb.append(ctx.followUpAllowed() ? "A follow-up is allowed.\n" : "A follow-up is NOT allowed now.\n");

        sb.append("\nLast question (").append(ctx.currentQuestion().getTopic()).append(", ")
                .append(ctx.currentQuestion().getCategory()).append(", ").append(ctx.currentQuestion().getDifficulty())
                .append("): ").append(ctx.currentQuestion().getText()).append("\n");
        if (ctx.answeredFollowUp() != null) {
            sb.append("The answer was to your follow-up: ").append(ctx.answeredFollowUp()).append("\n");
        }
        sb.append("Grade: overall ").append(g.overall()).append(", correctness ").append(g.correctness())
                .append(", depth ").append(g.depth()).append(", clarity ").append(g.clarity()).append(".\n");
        if (!g.missedPoints().isEmpty()) {
            sb.append("Missed: ").append(String.join("; ", g.missedPoints())).append("\n");
        }
        if (g.hasFollowUp()) {
            sb.append("The grader suggests this follow-up: ").append(g.followUpQuestion()).append("\n");
        }

        List<Attempt> earlier = ctx.sessionAttempts();
        if (earlier != null && !earlier.isEmpty()) {
            sb.append("\nThis interview so far (oldest first):\n");
            sb.append(earlier.stream()
                    .map(a -> "- " + a.getTopic() + (a.isFollowUp() ? " (follow-up)" : "") + ": " + a.getOverall() + "/10")
                    .collect(Collectors.joining("\n")));
            sb.append("\n");
        }
        return sb.toString();
    }

    private static Map<String, Object> describe(AgentDecision d) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("kind", d.kind().name());
        if (d.followUp() != null) {
            m.put("followUp", d.followUp());
        }
        if (d.question() != null) {
            m.put("questionId", d.question().getId());
            m.put("topic", d.question().getTopic());
            m.put("difficulty", d.question().getDifficulty());
        }
        m.put("noteToCandidate", d.noteToCandidate());
        m.put("reason", d.reason());
        return m;
    }

    /** The agent can use a different provider and model from the grader, e.g. a smaller, cheaper one. */
    private static ChatModel buildModel(InterviewerProperties.Agent a) {
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(10));
        factory.setReadTimeout(Duration.ofSeconds(30));
        OpenAiApi api = OpenAiApi.builder()
                .baseUrl(a.baseUrl())
                .apiKey(a.apiKey() == null || a.apiKey().isBlank() ? "unset" : a.apiKey())
                .completionsPath(a.completionsPath())
                .restClientBuilder(RestClient.builder().requestFactory(factory))
                .build();
        return OpenAiChatModel.builder()
                .openAiApi(api)
                .defaultOptions(OpenAiChatOptions.builder().model(a.model()).temperature(a.temperature()).build())
                // no hidden retries: on any error the rule-based picker takes over at once
                .retryTemplate(RetryTemplate.builder().maxAttempts(1).build())
                .build();
    }

    private static String shorten(String s) {
        if (s == null) {
            return "";
        }
        String one = s.replace('\n', ' ');
        return one.length() <= 300 ? one : one.substring(0, 300) + "…";
    }
}
