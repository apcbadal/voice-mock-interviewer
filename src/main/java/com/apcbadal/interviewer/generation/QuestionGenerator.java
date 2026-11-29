package com.apcbadal.interviewer.generation;

import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.stereotype.Component;

import com.apcbadal.interviewer.config.InterviewerProperties;
import com.apcbadal.interviewer.domain.Category;
import com.apcbadal.interviewer.domain.Question;
import com.apcbadal.interviewer.domain.UserProfile;
import com.apcbadal.interviewer.embedding.EmbeddingClient;
import com.apcbadal.interviewer.repo.QuestionRepository;

/**
 * Creates a new interview question with the LLM and stores it, so it is reused for every user.
 * Duplicates are avoided three ways:
 * 1. the prompt lists the last 100 questions for the topic and forbids repeating them;
 * 2. pg_trgm rejects near-identical wording;
 * 3. pgvector + Gemini embeddings reject questions with the same meaning in different words.
 */
@Component
public class QuestionGenerator {

    private static final Logger log = LoggerFactory.getLogger(QuestionGenerator.class);

    /** 0..1 trigram similarity above which a generated question counts as a duplicate. */
    static final double MAX_SIMILARITY = 0.45;
    private static final int ATTEMPTS = 3;

    record Generated(String question, String difficulty, List<String> keyPoints) {
    }

    private final ChatClient chat;
    private final QuestionRepository questions;
    private final EmbeddingClient embeddings;
    private final int contextSize;
    private final double semanticThreshold;

    public QuestionGenerator(ChatClient chat, QuestionRepository questions, EmbeddingClient embeddings,
                             InterviewerProperties props) {
        this.chat = chat;
        this.questions = questions;
        this.embeddings = embeddings;
        this.contextSize = props.questions().generationContext();
        this.semanticThreshold = props.embedding().duplicateThreshold();
    }

    public Optional<Question> generate(String topic, String topicLabel, Category category, String difficulty,
                                       UserProfile profile) {
        return generate(topic, topicLabel, category, difficulty, profile, null);
    }

    /**
     * @param angle optional sub-topic the interviewer agent wants covered, e.g. "consumer group rebalancing"
     */
    public Optional<Question> generate(String topic, String topicLabel, Category category, String difficulty,
                                       UserProfile profile, String angle) {
        List<String> existing = questions.recentTexts(topic, contextSize);
        String tooSimilarTo = null;

        for (int attempt = 1; attempt <= ATTEMPTS; attempt++) {
            Generated g;
            try {
                g = chat.prompt()
                        .system(systemPrompt(category))
                        .user(userPrompt(topicLabel, category, difficulty, profile, existing, tooSimilarTo, angle))
                        .call()
                        .entity(Generated.class);
            } catch (Exception e) {
                log.warn("Question generation failed for {}: {}", topic, e.getMessage());
                return Optional.empty();
            }
            if (g == null || g.question() == null || g.question().isBlank()
                    || g.keyPoints() == null || g.keyPoints().size() < 2) {
                continue;
            }
            String text = g.question().trim();
            double similarity = questions.maxSimilarity(topic, text);
            if (similarity >= MAX_SIMILARITY) {
                log.info("Rejected near-duplicate for {} (similarity {}): {}", topic, similarity, text);
                tooSimilarTo = text;
                continue;
            }
            Optional<float[]> vector = embeddings.embed(text);
            if (vector.isPresent()) {
                double semantic = questions.maxCosineSimilarity(topic, EmbeddingClient.literal(vector.get()));
                if (semantic >= semanticThreshold) {
                    log.info("Rejected same-meaning question for {} (cosine {}): {}", topic, semantic, text);
                    tooSimilarTo = text;
                    continue;
                }
                log.debug("Closest existing question in {} has cosine {}", topic, semantic);
            }
            String diff = difficulty; // keep the requested rung so the difficulty ramp stays predictable
            List<String> points = g.keyPoints().stream().map(String::trim).filter(s -> !s.isEmpty()).limit(6).toList();
            Question saved = questions.save(Question.generated(topic, category, diff, text, points, profile.getChatId()));
            vector.ifPresent(v -> questions.setEmbedding(saved.getId(), EmbeddingClient.literal(v)));
            log.info("Generated question {} for {} ({})", saved.getId(), topic, diff);
            return Optional.of(saved);
        }
        return Optional.empty();
    }

    private static String systemPrompt(Category category) {
        String style = switch (category) {
            case ALGORITHMS -> """
                    Ask an algorithm / data-structure problem that can be answered OUT LOUD in 2-4 minutes:
                    the candidate explains the approach, data structures, time and space complexity and edge cases.
                    State the problem fully with a small example input/output. No request to write long code.""";
            case SYSTEM_DESIGN -> """
                    Ask a scoped system design question answerable verbally in about 5 minutes.
                    Mention the scale or one key constraint so the candidate can discuss trade-offs.""";
            case LLD -> """
                    Ask a low-level design question: class/object design, design patterns, SOLID, or component design.""";
            case ARCHITECTURE -> """
                    Ask about software architecture: microservices, event-driven, DDD, API design, resilience, migrations.""";
            case PRODUCT -> """
                    Ask a product management interview question: product sense, metrics, prioritisation,
                    trade-offs, stakeholder handling or go-to-market. Give a concrete product scenario.""";
            case BEHAVIORAL -> """
                    Ask a behavioural question that invites a specific past story (situation, task, action, result).""";
            default -> """
                    Ask a practical technical question about the given technology: how it works, when to use what,
                    debugging, performance, or a real-world scenario. Avoid trivia and definitions-only questions.""";
        };
        return """
                You write interview questions for spoken mock interviews.
                %s
                Rules:
                - One question, at most 3 sentences, natural spoken English, no markdown, no code blocks.
                - It must be clearly different in substance from every question in the "already asked" list:
                  different sub-topic or scenario, not a rephrasing.
                - keyPoints: 3 to 6 short points a strong answer should cover; these are the grading rubric.
                - difficulty: easy, medium or hard. Match the target difficulty exactly:
                  easy = core concept or everyday usage; medium = how it works, trade-offs, a realistic scenario;
                  hard = deep internals, scale, failure modes, or a tricky design decision.
                """.formatted(style);
    }

    private static String userPrompt(String topicLabel, Category category, String difficulty, UserProfile profile,
                                     List<String> existing, String tooSimilarTo, String angle) {
        String asked = existing.isEmpty() ? "(none yet)"
                : existing.stream().map(q -> "- " + q).collect(Collectors.joining("\n"));
        return """
                Topic: %s (category: %s)
                Candidate: %s, %s years of experience
                Target difficulty: %s%s

                Already asked (do not repeat or paraphrase):
                %s
                %s""".formatted(
                topicLabel, category.label(), profile.roleEnum().label(),
                profile.getLevel() == null ? "3-5" : profile.getLevel(), difficulty,
                angle == null || angle.isBlank() ? "" : "\nAngle to cover: " + angle.trim(), asked,
                tooSimilarTo == null ? "" : "\nYour previous suggestion was too similar to an existing question: \""
                        + tooSimilarTo + "\". Pick a clearly different sub-topic.");
    }
}
