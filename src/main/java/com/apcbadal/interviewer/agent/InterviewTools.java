package com.apcbadal.interviewer.agent;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;

import com.apcbadal.interviewer.domain.Category;
import com.apcbadal.interviewer.domain.Question;
import com.apcbadal.interviewer.domain.StackItem;
import com.apcbadal.interviewer.embedding.EmbeddingClient;
import com.apcbadal.interviewer.generation.QuestionGenerator;
import com.apcbadal.interviewer.profile.StackCatalog;
import com.apcbadal.interviewer.repo.AttemptRepository;
import com.apcbadal.interviewer.repo.QuestionRepository;
import com.apcbadal.interviewer.repo.StackItemRepository;

/**
 * The tools the interviewer agent can call. A new instance is made for every decision, so it holds
 * that one user's context and never leaks between chats.
 *
 * Read tools: get_user_profile, get_weak_topics, find_similar_questions.
 * Action tools (the first valid one ends the turn): ask_follow_up, ask_question, generate_question.
 * Every action is checked by {@link AgentRules}; a rejected action returns the reason to the model.
 */
public class InterviewTools {

    private static final int SIMILAR_LIMIT = 5;

    private final AgentContext ctx;
    private final StackItemRepository stack;
    private final AttemptRepository attempts;
    private final QuestionRepository questions;
    private final QuestionGenerator generator;
    private final EmbeddingClient embeddings;
    private final int repeatMinDays;

    private final List<Map<String, Object>> trace = new ArrayList<>();
    private AgentDecision decision;

    public InterviewTools(AgentContext ctx, StackItemRepository stack, AttemptRepository attempts,
                          QuestionRepository questions, QuestionGenerator generator, EmbeddingClient embeddings,
                          int repeatMinDays) {
        this.ctx = ctx;
        this.stack = stack;
        this.attempts = attempts;
        this.questions = questions;
        this.generator = generator;
        this.embeddings = embeddings;
        this.repeatMinDays = repeatMinDays;
    }

    public AgentDecision decision() {
        return decision;
    }

    /** Every tool call with its arguments and a short result, in order. Stored as jsonb. */
    public List<Map<String, Object>> trace() {
        return trace;
    }

    // ------------------------------------------------------------------ read tools

    @Tool(name = "get_user_profile", description = """
            The candidate's role, years of experience and tech stack. Tier 1 is their primary stack, \
            higher tiers are secondary. Use the topic slugs from here when asking or generating questions.""")
    public Map<String, Object> getUserProfile() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("role", ctx.profile() == null ? "Software engineer" : ctx.profile().roleEnum().label());
        out.put("yearsOfExperience", ctx.level());
        List<Map<String, Object>> items = new ArrayList<>();
        for (StackItem s : stack.findByChatIdOrderByTierAscIdAsc(ctx.chatId())) {
            items.add(Map.of("topic", String.valueOf(s.getTopic()), "name", String.valueOf(s.getDisplayName()),
                    "category", String.valueOf(s.getCategory()), "tier", s.getTier()));
        }
        out.put("stack", items);
        List<String> other = new ArrayList<>();
        if (ctx.profile() != null) {
            ctx.profile().roleEnum().mix().forEach((c, w) -> {
                if (!c.stackBased() && w != null && w > 0) {
                    other.add(c.slug());
                }
            });
        }
        out.put("otherCategories", other);
        record("get_user_profile", Map.of(), items.size() + " stack items");
        return out;
    }

    @Tool(name = "get_weak_topics", description = """
            Topics the candidate has practised across all interviews, weakest average score first, \
            plus stack topics they have never practised. Use it to aim the next question at real gaps.""")
    public Map<String, Object> getWeakTopics() {
        List<Map<String, Object>> practised = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (Object[] row : attempts.topicStats(ctx.chatId())) {
            String topic = (String) row[1];
            seen.add(topic);
            practised.add(Map.of("topic", topic, "category", String.valueOf(row[0]),
                    "averageScore", Math.round(((Number) row[2]).doubleValue() * 10) / 10.0,
                    "answers", ((Number) row[3]).intValue()));
            if (practised.size() == 8) {
                break;
            }
        }
        List<String> never = stack.findByChatIdOrderByTierAscIdAsc(ctx.chatId()).stream()
                .map(StackItem::getTopic).filter(t -> !seen.contains(t)).toList();
        record("get_weak_topics", Map.of(), practised.size() + " practised, " + never.size() + " never practised");
        return Map.of("weakestFirst", practised, "neverPractised", never);
    }

    @Tool(name = "find_similar_questions", description = """
            Vector search over the saved question bank (pgvector). Describe what you want to ask; returns the \
            closest saved questions in that topic with a similarity from 0 to 1, and whether each may be asked now. \
            Always call this before generate_question. If an allowed question has similarity 0.75 or more, ask it \
            with ask_question instead of generating a new one.""")
    public List<Map<String, Object>> findSimilarQuestions(
            @ToolParam(description = "topic slug, e.g. kafka, react, system-design") String topic,
            @ToolParam(description = "what you want to ask about, in one sentence") String idea) {
        if (topic == null || topic.isBlank() || idea == null || idea.isBlank()) {
            record("find_similar_questions", Map.of(), "rejected: topic and idea are required");
            return List.of();
        }
        String vector = null;
        if (embeddings.enabled()) {
            vector = embeddings.embed(idea).map(EmbeddingClient::literal).orElse(null);
        }
        List<Object[]> rows = vector != null
                ? questions.nearestByEmbedding(topic, vector, SIMILAR_LIMIT)
                : questions.nearestByText(topic, idea, SIMILAR_LIMIT);

        List<Long> askedThisSession = askedThisSession();
        Instant now = Instant.now();
        List<Map<String, Object>> out = new ArrayList<>();
        for (Object[] row : rows) {
            long id = ((Number) row[0]).longValue();
            Optional<String> blocked = questions.findById(id).flatMap(q -> AgentRules.checkQuestion(
                    ctx, q, askedThisSession, attempts.lastAnswered(ctx.chatId(), id), repeatMinDays, now));
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", id);
            m.put("question", row[1]);
            m.put("difficulty", row[2]);
            m.put("similarity", Math.round(((Number) row[3]).doubleValue() * 100) / 100.0);
            m.put("allowed", blocked.isEmpty());
            blocked.ifPresent(b -> m.put("notAllowedBecause", b));
            out.add(m);
        }
        record("find_similar_questions", Map.of("topic", String.valueOf(topic), "idea", String.valueOf(idea)),
                out.size() + " results" + (vector == null ? " (text search)" : ""));
        return out;
    }

    // ------------------------------------------------------------------ action tools

    @Tool(name = "ask_follow_up", description = """
            ACTION. Ask one probing follow-up on the answer just given, the way a real interviewer would. \
            Use it when the answer was decent but left a gap worth probing. Ends your turn.""")
    public String askFollowUp(
            @ToolParam(description = "the follow-up question, spoken English, one or two sentences") String question,
            @ToolParam(description = "why you chose this, for the interview log") String reason) {
        if (decision != null) {
            return alreadyDecided();
        }
        Optional<String> blocked = AgentRules.checkFollowUp(ctx, question);
        if (blocked.isPresent()) {
            return reject("ask_follow_up", Map.of("question", String.valueOf(question)), blocked.get());
        }
        decision = AgentDecision.followUp(question.trim(), reason);
        record("ask_follow_up", Map.of("question", question, "reason", String.valueOf(reason)), "accepted");
        return "Done. The follow-up will be asked. Stop now.";
    }

    @Tool(name = "ask_question", description = """
            ACTION. Ask a saved question by its id from find_similar_questions. Ends your turn.""")
    public String askQuestion(
            @ToolParam(description = "question id") long questionId,
            @ToolParam(description = "one short sentence shown to the candidate about why this comes next, "
                    + "e.g. 'Your Spring answers were strong, so let's move to Kafka.'", required = false)
            String noteToCandidate,
            @ToolParam(description = "why you chose this, for the interview log") String reason) {
        if (decision != null) {
            return alreadyDecided();
        }
        Question q = questions.findById(questionId).orElse(null);
        Optional<String> blocked = AgentRules.checkQuestion(ctx, q, askedThisSession(),
                q == null ? null : attempts.lastAnswered(ctx.chatId(), questionId), repeatMinDays, Instant.now());
        if (blocked.isPresent()) {
            return reject("ask_question", Map.of("questionId", questionId), blocked.get());
        }
        decision = AgentDecision.question(q, false, noteToCandidate, reason);
        record("ask_question", Map.of("questionId", questionId, "reason", String.valueOf(reason)), "accepted");
        return "Done. Question " + questionId + " will be asked. Stop now.";
    }

    @Tool(name = "generate_question", description = """
            ACTION. Write and save a brand-new question, then ask it. Only use it when find_similar_questions \
            found nothing allowed and close enough. Duplicates are rejected automatically. Ends your turn.""")
    public String generateQuestion(
            @ToolParam(description = "topic slug from get_user_profile, or the category slug for "
                    + "system-design, architecture, algorithms, design, product, behavioral") String topic,
            @ToolParam(description = "category slug, e.g. tech-stack, language, database, cloud-devops, "
                    + "system-design, architecture, algorithms, design, product, behavioral") String category,
            @ToolParam(description = "easy, medium or hard") String difficulty,
            @ToolParam(description = "the specific angle to cover, one sentence") String idea,
            @ToolParam(description = "one short sentence shown to the candidate about why this comes next",
                    required = false) String noteToCandidate,
            @ToolParam(description = "why you chose this, for the interview log") String reason) {
        if (decision != null) {
            return alreadyDecided();
        }
        Category c = Category.fromSlug(category).orElse(null);
        String diff = difficulty == null ? null : difficulty.trim().toLowerCase();
        List<StackItem> items = stack.findByChatIdOrderByTierAscIdAsc(ctx.chatId());
        Optional<String> blocked = AgentRules.checkGeneration(ctx, topic, c, diff, items);
        Map<String, Object> args = Map.of("topic", String.valueOf(topic), "category", String.valueOf(category),
                "difficulty", String.valueOf(difficulty), "idea", String.valueOf(idea));
        if (blocked.isPresent()) {
            return reject("generate_question", args, blocked.get());
        }
        String label = items.stream().filter(s -> s.getTopic().equals(topic)).map(StackItem::getDisplayName)
                .findFirst().orElse(StackCatalog.bySlug(topic).map(StackCatalog.Tech::label).orElse(c.label()));
        Optional<Question> q = generator.generate(topic, label, c, diff, ctx.profile(), idea);
        if (q.isEmpty()) {
            return reject("generate_question", args, "generation failed or only produced duplicates; "
                    + "ask an allowed saved question instead");
        }
        decision = AgentDecision.question(q.get(), true, noteToCandidate, reason);
        record("generate_question", args, "saved as question " + q.get().getId());
        return "Done. New question " + q.get().getId() + " will be asked. Stop now.";
    }

    // ------------------------------------------------------------------ helpers

    private List<Long> askedThisSession() {
        return attempts.questionIdsInSession(ctx.sessionId());
    }

    private String reject(String tool, Map<String, Object> args, String why) {
        record(tool, args, "rejected: " + why);
        return "Not allowed: " + why + ". Choose again.";
    }

    private String alreadyDecided() {
        return "You already decided the next step. Stop now.";
    }

    private void record(String tool, Map<String, Object> args, String result) {
        Map<String, Object> step = new LinkedHashMap<>();
        step.put("tool", tool);
        step.put("args", args);
        step.put("result", result);
        trace.add(step);
    }
}
