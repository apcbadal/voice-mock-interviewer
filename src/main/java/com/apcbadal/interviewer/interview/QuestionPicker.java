package com.apcbadal.interviewer.interview;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ThreadLocalRandom;

import org.springframework.stereotype.Component;

import com.apcbadal.interviewer.config.InterviewerProperties;
import com.apcbadal.interviewer.domain.Category;
import com.apcbadal.interviewer.domain.InterviewSession;
import com.apcbadal.interviewer.domain.Question;
import com.apcbadal.interviewer.domain.StackItem;
import com.apcbadal.interviewer.domain.UserProfile;
import com.apcbadal.interviewer.generation.QuestionGenerator;
import com.apcbadal.interviewer.profile.StackCatalog;
import com.apcbadal.interviewer.profile.TopicNormalizer.Topic;
import com.apcbadal.interviewer.repo.AttemptRepository;
import com.apcbadal.interviewer.repo.QuestionRepository;
import com.apcbadal.interviewer.repo.StackItemRepository;

/**
 * Picks the next question:
 * 1. category: session focus, else weighted by the role's mix;
 * 2. topic: for stack categories, a stack item weighted by tier (primary > secondary > tertiary)
 *    and by weakness (lower average score = more likely); otherwise the category itself;
 * Difficulty comes from the session's {@link DifficultyLadder} rung (starts easy, adapts per answer).
 * 3. question, in this order:
 *    - sometimes (revisionChance) a revision of one the user answered 5–10+ days ago, weakest score first;
 *    - an existing question the user has never answered;
 *    - a newly generated question (saved for everyone);
 *    - if generation fails, any revision candidate.
 */
@Component
public class QuestionPicker {

    private static final double[] TIER_WEIGHT = {0, 1.0, 0.5, 0.3, 0.15};

    private final QuestionRepository questions;
    private final AttemptRepository attempts;
    private final StackItemRepository stack;
    private final QuestionGenerator generator;
    private final InterviewerProperties.Questions settings;

    public QuestionPicker(QuestionRepository questions, AttemptRepository attempts, StackItemRepository stack,
                          QuestionGenerator generator, InterviewerProperties props) {
        this.questions = questions;
        this.attempts = attempts;
        this.stack = stack;
        this.generator = generator;
        this.settings = props.questions();
    }

    public Optional<Question> next(InterviewSession session, UserProfile profile, Topic focusTopic) {
        long chatId = session.getChatId();
        Topic topic = focusTopic != null ? focusTopic : chooseTopic(session, profile);
        String difficulty = session.getDifficulty() != null ? session.getDifficulty()
                : DifficultyLadder.start(profile.getLevel());

        List<Long> excluded = new ArrayList<>(attempts.questionIdsInSession(session.getId()));
        if (session.getCurrentQuestion() != null) {
            excluded.add(session.getCurrentQuestion().getId());
        }
        excluded.add(-1L);

        Optional<Question> revision = questions.findRevision(topic.slug(), difficulty, chatId, excluded,
                settings.repeatMinDays(), Math.max(settings.repeatMinDays(), settings.repeatMaxDays()));
        if (revision.isPresent() && ThreadLocalRandom.current().nextDouble() < settings.revisionChance()) {
            return revision;
        }
        // Exact difficulty first; generate one at that difficulty rather than serving a harder/easier one.
        return questions.findNeverSeen(topic.slug(), difficulty, chatId, excluded)
                .or(() -> generator.generate(topic.slug(), topic.label(), topic.category(), difficulty, profile))
                .or(() -> questions.findNeverSeenNearest(topic.slug(), difficulty, chatId, excluded))
                .or(() -> revision);
    }

    private Topic chooseTopic(InterviewSession session, UserProfile profile) {
        List<StackItem> items = stack.findByChatIdOrderByTierAscIdAsc(profile.getChatId());
        Map<String, Double> avg = averageByTopic(profile.getChatId());

        Category category = session.getFocusCategory() != null
                ? Category.fromSlug(session.getFocusCategory()).orElse(Category.TECH_STACK)
                : chooseCategory(profile, items);

        if (!category.stackBased()) {
            return new Topic(category.slug(), category.label(), category);
        }
        List<StackItem> inCategory = items.stream().filter(i -> i.getCategory().equals(category.slug())).toList();
        if (inCategory.isEmpty()) {
            // e.g. /focus database with no database in the stack: use a generic topic for the category
            String slug = switch (category) {
                case DATABASE -> "sql";
                case LANGUAGE -> "java";
                case CLOUD_DEVOPS -> "aws";
                default -> "system-design";
            };
            var tech = StackCatalog.bySlug(slug);
            return tech.map(t -> new Topic(t.slug(), t.label(), t.category()))
                    .orElse(new Topic(Category.SYSTEM_DESIGN.slug(), Category.SYSTEM_DESIGN.label(), Category.SYSTEM_DESIGN));
        }
        StackItem item = weightedPick(inCategory, i -> tierWeight(i.getTier()) * weaknessWeight(avg.get(i.getTopic())));
        return new Topic(item.getTopic(), item.getDisplayName(), category);
    }

    private Category chooseCategory(UserProfile profile, List<StackItem> items) {
        Map<Category, Integer> mix = new HashMap<>(profile.roleEnum().mix());
        // Drop stack categories the user has nothing in, so a Product Manager never gets "Java".
        mix.entrySet().removeIf(e -> e.getKey().stackBased()
                && items.stream().noneMatch(i -> i.getCategory().equals(e.getKey().slug())));
        if (mix.isEmpty()) {
            return Category.BEHAVIORAL;
        }
        List<Map.Entry<Category, Integer>> entries = new ArrayList<>(mix.entrySet());
        return weightedPick(entries, e -> (double) e.getValue()).getKey();
    }

    private Map<String, Double> averageByTopic(long chatId) {
        Map<String, Double> avg = new HashMap<>();
        for (Object[] row : attempts.topicStats(chatId)) {
            avg.put((String) row[1], ((Number) row[2]).doubleValue());
        }
        return avg;
    }

    /** Level-based difficulty mix. */
    static String chooseDifficulty(String level) {
        double r = ThreadLocalRandom.current().nextDouble();
        return switch (level == null ? "3-5" : level) {
            case "0-2" -> r < 0.6 ? "easy" : "medium";
            case "5-8" -> r < 0.5 ? "medium" : "hard";
            case "8+" -> r < 0.3 ? "medium" : "hard";
            default -> r < 0.15 ? "easy" : r < 0.8 ? "medium" : "hard";
        };
    }

    private static double tierWeight(int tier) {
        return TIER_WEIGHT[Math.max(1, Math.min(tier, TIER_WEIGHT.length - 1))];
    }

    /** Unpractised topics get a small boost; weak topics up to 1.5x; strong ones down to 0.5x. */
    private static double weaknessWeight(Double average) {
        if (average == null) {
            return 1.2;
        }
        return Math.max(0.5, 1.5 - average / 10.0);
    }

    private static <T> T weightedPick(List<T> items, java.util.function.ToDoubleFunction<T> weight) {
        double total = items.stream().mapToDouble(weight).sum();
        double r = ThreadLocalRandom.current().nextDouble() * total;
        for (T item : items) {
            r -= weight.applyAsDouble(item);
            if (r <= 0) {
                return item;
            }
        }
        return items.get(items.size() - 1);
    }
}
