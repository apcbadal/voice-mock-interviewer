package com.apcbadal.interviewer.tutor;

import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.stereotype.Service;

import com.apcbadal.interviewer.bot.BotMessenger;
import com.apcbadal.interviewer.domain.Question;
import com.apcbadal.interviewer.domain.StackItem;
import com.apcbadal.interviewer.domain.UserProfile;
import com.apcbadal.interviewer.embedding.EmbeddingClient;
import com.apcbadal.interviewer.interview.UsageLimiter;
import com.apcbadal.interviewer.profile.ProfileService;
import com.apcbadal.interviewer.repo.QuestionRepository;

/**
 * Answers questions the user asks (typed, spoken, or /ask), tailored to their role, level and stack.
 * Also produces the "💡 Ideal answer" for interview questions.
 * Answers to same-meaning questions at the same level are reused via embeddings to save LLM quota.
 */
@Service
public class TutorService {

    private static final Logger log = LoggerFactory.getLogger(TutorService.class);
    /** Cosine similarity at or above which an earlier answer is reused. Stricter than the duplicate check. */
    private static final double REUSE_THRESHOLD = 0.95;
    private static final int MAX_QUESTION_LENGTH = 1000;

    private static final String TUTOR_PROMPT = """
            You are a friendly senior engineer and interview coach answering a candidate's question in a chat.
            Answer accurately and practically for someone preparing for interviews.
            Format for a plain-text chat (no markdown, no #, no **, no tables):
            - start with a direct 1-2 sentence answer;
            - then 3-6 short points using "- " bullets (how it works, when to use, pitfalls, trade-offs);
            - a tiny example if it helps (code only if essential, max 8 lines);
            - end with one line "Interview tip:" saying how to say this well in an interview.
            Keep it under 250 words. Match the depth to the candidate's experience level.
            If the question is not about technology, careers, interviews, product or soft skills,
            answer briefly and steer back to interview prep.
            """;

    private static final String MODEL_ANSWER_PROMPT = """
            You write the ideal spoken answer to an interview question, as a strong candidate would say it
            in about 90 seconds. Cover every key point naturally, with a clear structure
            (for behavioural questions use situation, task, action, result with a realistic example).
            Plain text only, no markdown. Under 220 words. After the answer add one line starting with
            "Why it works:" explaining the structure in one sentence.
            """;

    private final ChatClient chat;
    private final TutorRepository tutor;
    private final QuestionRepository questions;
    private final EmbeddingClient embeddings;
    private final ProfileService profiles;
    private final UsageLimiter limiter;
    private final BotMessenger bot;

    public TutorService(ChatClient chat, TutorRepository tutor, QuestionRepository questions,
                        EmbeddingClient embeddings, ProfileService profiles, UsageLimiter limiter, BotMessenger bot) {
        this.chat = chat;
        this.tutor = tutor;
        this.questions = questions;
        this.embeddings = embeddings;
        this.profiles = profiles;
        this.limiter = limiter;
        this.bot = bot;
    }

    public void ask(long chatId, String questionText) {
        if (questionText == null || questionText.isBlank()) {
            bot.text(chatId, "Ask me anything, e.g. /ask How does Kafka guarantee ordering?");
            return;
        }
        if (limiter.overLimit(chatId)) {
            return;
        }
        String q = questionText.length() > MAX_QUESTION_LENGTH ? questionText.substring(0, MAX_QUESTION_LENGTH) : questionText;
        Optional<UserProfile> profile = profiles.find(chatId);
        String level = profile.map(UserProfile::getLevel).orElse("3-5");

        Optional<float[]> vector = embeddings.embed(q);
        String answer = vector.flatMap(v -> tutor.findSimilarAnswer(EmbeddingClient.literal(v), level, REUSE_THRESHOLD)
                        .stream().findFirst())
                .orElse(null);
        boolean reused = answer != null;

        if (!reused) {
            try {
                answer = chat.prompt()
                        .system(TUTOR_PROMPT)
                        .user(context(chatId, profile) + "\n\nQuestion: " + q)
                        .call()
                        .content();
            } catch (Exception e) {
                log.warn("Tutor answer failed: {}", e.getMessage());
                bot.text(chatId, "I couldn't answer that right now (the AI service may be busy). Try again in a minute.");
                return;
            }
        }
        if (answer == null || answer.isBlank()) {
            bot.text(chatId, "I couldn't come up with an answer. Try rephrasing the question.");
            return;
        }
        TutorQuestion saved = tutor.save(new TutorQuestion(chatId, level, q, answer.trim()));
        if (!reused) {
            vector.ifPresent(v -> tutor.setEmbedding(saved.getId(), EmbeddingClient.literal(v)));
        }
        bot.text(chatId, "💬 " + answer.trim());
    }

    /** "💡 Ideal answer" for an interview question; generated once and cached on the question. */
    public void modelAnswer(long chatId, long questionId) {
        Optional<Question> maybe = questions.findById(questionId);
        if (maybe.isEmpty()) {
            return;
        }
        Question q = maybe.get();
        if (q.getModelAnswer() == null) {
            if (limiter.overLimit(chatId)) {
                return;
            }
            try {
                String points = q.getKeyPoints().stream().map(p -> "- " + p).collect(Collectors.joining("\n"));
                String answer = chat.prompt()
                        .system(MODEL_ANSWER_PROMPT)
                        .user("Topic: " + q.getTopic() + " (" + q.categoryEnum().label() + ", " + q.getDifficulty() + ")\n"
                                + "Question: " + q.getText() + "\nKey points to cover:\n" + points)
                        .call()
                        .content();
                if (answer == null || answer.isBlank()) {
                    bot.text(chatId, "Couldn't generate the ideal answer right now. Try again later.");
                    return;
                }
                q.setModelAnswer(answer.trim());
                questions.save(q);
            } catch (Exception e) {
                log.warn("Model answer failed: {}", e.getMessage());
                bot.text(chatId, "Couldn't generate the ideal answer right now. Try again in a minute.");
                return;
            }
        }
        bot.text(chatId, "💡 Ideal answer\n\n" + q.getText() + "\n\n" + q.getModelAnswer());
    }

    private String context(long chatId, Optional<UserProfile> profile) {
        if (profile.isEmpty() || profile.get().getRole() == null) {
            return "Candidate: software engineer preparing for interviews.";
        }
        List<StackItem> stack = profiles.stackOf(chatId);
        String tech = stack.stream().map(StackItem::getDisplayName).collect(Collectors.joining(", "));
        UserProfile p = profile.get();
        return "Candidate: " + p.roleEnum().label() + ", " + (p.getLevel() == null ? "3-5" : p.getLevel())
                + " years of experience" + (tech.isBlank() ? "" : ", stack: " + tech) + ".";
    }
}
