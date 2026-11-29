package com.apcbadal.interviewer.config;

import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties(prefix = "interviewer")
public record InterviewerProperties(
        Bot bot,
        Stt stt,
        Tts tts,
        Embedding embedding,
        Questions questions,
        @DefaultValue Grading grading,
        @DefaultValue Evals evals,
        @DefaultValue Agent agent,
        @DefaultValue Coach coach,
        @DefaultValue Reminders reminders,
        @DefaultValue("/tmp/interviewer") String workDir) {

    /**
     * Answer grading.
     * responseFormat: json_schema (strict structured output), json_object, or none.
     * temperature: 0 keeps scores repeatable, which the eval suite relies on.
     */
    public record Grading(
            @DefaultValue("json_schema") String responseFormat,
            @DefaultValue("0.0") double temperature) {
    }

    /**
     * Golden-set evals, run inside the app.
     * delayMs: pause between grading calls so an eval stays under Groq's free 8K tokens/minute and
     * leaves room for live users. autoRun: evaluate every new candidate prompt without being asked.
     */
    public record Evals(
            @DefaultValue("30000") long delayMs,
            @DefaultValue("true") boolean autoRun) {
    }

    /**
     * The interviewer agent that picks the next step after each answer. It can use a different
     * OpenAI-compatible provider and model from the grader (default: Groq's smaller gpt-oss-20b).
     * maxRounds and timeoutSeconds bound the tool loop; past them the rule-based picker is used.
     */
    public record Agent(
            @DefaultValue("true") boolean enabled,
            @DefaultValue("https://api.groq.com/openai") String baseUrl,
            @DefaultValue("/v1/chat/completions") String completionsPath,
            @DefaultValue("") String apiKey,
            @DefaultValue("openai/gpt-oss-20b") String model,
            @DefaultValue("0.2") double temperature,
            @DefaultValue("low") String reasoningEffort,
            @DefaultValue("4") int maxRounds,
            @DefaultValue("45") int timeoutSeconds) {
    }

    /**
     * The Coach writes each user's weekly weak-areas report (Sunday 18:00 India time by default).
     * minAnswers: answers needed in the week to get a report. delayMs: pause between users.
     */
    public record Coach(
            @DefaultValue("true") boolean enabled,
            @DefaultValue("openai/gpt-oss-120b") String model,
            @DefaultValue("0.4") double temperature,
            @DefaultValue("3") int minAnswers,
            @DefaultValue("20000") long delayMs) {
    }

    /**
     * Practice reminders. The minute job sends due reminders; the nightly job learns practice times.
     * Plain-language scheduling uses the agent model and is gated by the reminder eval.
     * evalDelayMs: pause between eval cases, to stay inside Groq's free per-minute limits.
     */
    public record Reminders(
            @DefaultValue("true") boolean enabled,
            @DefaultValue("8000") long evalDelayMs) {
    }

    /** Gemini embeddings used for semantic duplicate detection. Disabled when the key is empty. */
    public record Embedding(
            @DefaultValue("") String apiKey,
            @DefaultValue("gemini-embedding-001") String model,
            @DefaultValue("768") int dimensions,
            /* cosine similarity (0..1) at or above which a new question counts as a duplicate */
            @DefaultValue("0.88") double duplicateThreshold) {

        public boolean enabled() {
            return apiKey != null && !apiKey.isBlank();
        }
    }

    /** Question selection. */
    public record Questions(
            /* a question you answered can come back after 5–10 days (spread per question) */
            @DefaultValue("5") int repeatMinDays,
            @DefaultValue("10") int repeatMaxDays,
            /* share of questions that are deliberate revision of ones you scored low on */
            @DefaultValue("0.2") double revisionChance,
            /* how many recent questions the LLM sees so it doesn't repeat them */
            @DefaultValue("100") int generationContext) {
    }

    public record Bot(
            String token,
            /* Comma-separated chat IDs allowed to use the bot. Empty = open to anyone (friends). */
            @DefaultValue("") String allowedChatIds,
            /* Comma-separated chat IDs with no daily limit (you). */
            @DefaultValue("") String adminChatIds,
            /* Graded answers per user per rolling 24 h, to protect the shared LLM quota. */
            @DefaultValue("40") int dailyAnswerLimit,
            @DefaultValue("5") int questionsPerSession,
            @DefaultValue("1") int maxFollowUps) {

        public Set<Long> allowedChatIdSet() {
            return parse(allowedChatIds);
        }

        public Set<Long> adminChatIdSet() {
            return parse(adminChatIds);
        }

        private static Set<Long> parse(String csv) {
            if (csv == null || csv.isBlank()) {
                return Set.of();
            }
            return Arrays.stream(csv.split(","))
                    .map(String::trim)
                    .filter(s -> !s.isEmpty())
                    .map(Long::parseLong)
                    .collect(Collectors.toUnmodifiableSet());
        }
    }

    public record Stt(
            /* "local" = whisper.cpp server, "groq" = Groq hosted Whisper */
            @DefaultValue("local") String provider,
            @DefaultValue("http://localhost:8080") String whisperUrl,
            @DefaultValue("") String groqApiKey,
            @DefaultValue("https://api.groq.com/openai/v1/audio/transcriptions") String groqUrl,
            @DefaultValue("whisper-large-v3-turbo") String groqModel,
            /* Vocabulary hint so Whisper spells tech terms correctly */
            @DefaultValue("Java, Spring Boot, Hibernate, JPA, Kafka, React, Redux, TypeScript, AWS, Lambda, DynamoDB, ECS, EKS, Kubernetes, Docker, CI/CD, REST, microservices, JVM, garbage collection")
            String vocabularyPrompt) {
    }

    public record Tts(
            @DefaultValue("true") boolean enabled,
            @DefaultValue("http://localhost:5000") String piperUrl) {
    }
}
