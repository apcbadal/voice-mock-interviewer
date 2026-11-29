package com.apcbadal.interviewer.grading;

import java.util.concurrent.ConcurrentHashMap;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.openai.api.ResponseFormat;
import org.springframework.stereotype.Component;

import com.apcbadal.interviewer.config.InterviewerProperties;
import com.apcbadal.interviewer.prompt.PromptStore;
import com.apcbadal.interviewer.prompt.PromptVersion;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Grades one answer with a grader prompt version from prompt_versions and returns a {@link Grade}.
 *
 * Works with any OpenAI-compatible provider (Groq, Gemini, OpenRouter, Claude). The response format
 * is configurable because providers differ:
 * <ul>
 *   <li>{@code json_schema}: strict structured output (Groq gpt-oss, Gemini, Claude, OpenAI). If the
 *       provider rejects the request (HTTP 400), it is retried once with no response format and the
 *       schema in the prompt, which every provider accepts.</li>
 *   <li>{@code json_object}: JSON mode with the schema in the prompt (Groq, Gemini; Claude rejects it).</li>
 *   <li>{@code none}: plain text with the schema in the prompt.</li>
 * </ul>
 * A rate-limit error (HTTP 429) is retried once after a pause, since free tiers hit it easily.
 */
@Component
public class AnswerGrader {

    /** A grade plus the prompt version that produced it, stored on the attempt. */
    public record Graded(Grade grade, int promptVersion) {
    }

    private static final Logger log = LoggerFactory.getLogger(AnswerGrader.class);
    private static final long RATE_LIMIT_PAUSE_MS = 20_000;

    private final ChatClient chat;
    private final PromptStore prompts;
    private final String responseFormat;
    private final double temperature;
    private final ObjectMapper json = new ObjectMapper()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
    private final ConcurrentHashMap<Long, GraderPrompts> rendered = new ConcurrentHashMap<>();

    public AnswerGrader(ChatClient chat, PromptStore prompts, InterviewerProperties props) {
        this.chat = chat;
        this.prompts = prompts;
        String format = props.grading().responseFormat();
        this.responseFormat = format == null ? "json_schema" : format.trim().toLowerCase();
        this.temperature = props.grading().temperature();
    }

    /** Grades with the live grader prompt. */
    public Graded grade(GradingRequest request) {
        GraderPrompts p = prompts(prompts.active(PromptVersion.GRADER));
        return new Graded(grade(request, p), p.version());
    }

    /** Parsed prompt for a version; versions never change once saved, so this is cached by id. */
    public GraderPrompts prompts(PromptVersion version) {
        return rendered.computeIfAbsent(version.id(), id -> GraderPrompts.from(version, json));
    }

    /** Grades with a specific prompt version (used by evals). */
    public Grade grade(GradingRequest request, GraderPrompts p) {
        try {
            return callWithFallback(request, p);
        } catch (RuntimeException e) {
            if (!isRateLimit(e)) {
                throw e;
            }
            log.warn("Grader hit the provider's rate limit, retrying in {} s", RATE_LIMIT_PAUSE_MS / 1000);
            sleep(RATE_LIMIT_PAUSE_MS);
            return callWithFallback(request, p);
        }
    }

    private Grade callWithFallback(GradingRequest request, GraderPrompts p) {
        if (!"json_schema".equals(responseFormat)) {
            return call(request, p, responseFormat);
        }
        try {
            return call(request, p, "json_schema");
        } catch (RuntimeException e) {
            if (!isBadRequest(e)) {
                throw e;
            }
            log.warn("Strict JSON schema grading was rejected ({}), retrying without a response format",
                    firstLine(e.getMessage()));
            return call(request, p, "none");
        }
    }

    private Grade call(GradingRequest request, GraderPrompts p, String format) {
        String system = p.system(request);
        OpenAiChatOptions.Builder options = OpenAiChatOptions.builder().temperature(temperature);
        switch (format) {
            case "json_schema" -> options.responseFormat(ResponseFormat.builder()
                    .type(ResponseFormat.Type.JSON_SCHEMA)
                    .jsonSchema(ResponseFormat.JsonSchema.builder()
                            .name("interview_grade")
                            .schema(p.schema())
                            .strict(true)
                            .build())
                    .build());
            case "json_object" -> {
                options.responseFormat(ResponseFormat.builder().type(ResponseFormat.Type.JSON_OBJECT).build());
                system += schemaInstructions(p);
            }
            default -> system += schemaInstructions(p);
        }

        String content = chat.prompt()
                .system(system)
                .user(p.user(request))
                .options(options.build())
                .call()
                .content();
        return parse(content);
    }

    private static String schemaInstructions(GraderPrompts p) {
        return "\n\n<schema>\nReturn one JSON object that matches this JSON Schema, with no other text:\n"
                + p.schema() + "\n</schema>\n";
    }

    /** Tolerates code fences or stray text around the JSON object. */
    Grade parse(String content) {
        if (content == null || content.isBlank()) {
            throw new IllegalStateException("Grader returned an empty response");
        }
        int start = content.indexOf('{');
        int end = content.lastIndexOf('}');
        if (start < 0 || end <= start) {
            throw new IllegalStateException("Grader response has no JSON object: " + abbreviate(content));
        }
        try {
            return json.readValue(content.substring(start, end + 1), Grade.class);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Grader returned invalid JSON: " + abbreviate(content), e);
        }
    }

    /** Spring AI reports HTTP errors as "429 - {body}" in the exception message. */
    static boolean isRateLimit(Throwable e) {
        String m = e.getMessage();
        return m != null && (m.startsWith("429") || m.contains("rate_limit"));
    }

    static boolean isBadRequest(Throwable e) {
        String m = e.getMessage();
        return m != null && (m.startsWith("400") || m.contains("json_validate_failed"));
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while waiting for the rate limit", ie);
        }
    }

    private static String firstLine(String s) {
        if (s == null) {
            return "";
        }
        int nl = s.indexOf('\n');
        return abbreviate(nl < 0 ? s : s.substring(0, nl));
    }

    private static String abbreviate(String s) {
        return s.length() <= 300 ? s : s.substring(0, 300) + "…";
    }
}
