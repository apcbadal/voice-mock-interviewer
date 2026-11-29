package com.apcbadal.interviewer.agent;

import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

import com.apcbadal.interviewer.domain.Category;
import com.apcbadal.interviewer.domain.Question;
import com.apcbadal.interviewer.domain.StackItem;
import com.apcbadal.interviewer.interview.DifficultyLadder;

/**
 * Hard limits on the agent, enforced in code. The model chooses within them; anything outside is
 * rejected with a reason the model can read and act on.
 */
public final class AgentRules {

    static final int MAX_FOLLOW_UP_CHARS = 400;

    private AgentRules() {
    }

    public static List<String> allowedDifficulties(AgentContext ctx) {
        return DifficultyLadder.allowedNext(ctx.currentDifficulty(), ctx.level());
    }

    /** Why a follow-up can't be asked, or empty if it can. */
    public static Optional<String> checkFollowUp(AgentContext ctx, String text) {
        if (!ctx.followUpAllowed()) {
            return Optional.of(ctx.answeredFollowUp() != null
                    ? "the last answer was already to a follow-up; move on to a new question"
                    : "the follow-up limit for this question is used up; move on to a new question");
        }
        if (text == null || text.isBlank()) {
            return Optional.of("the follow-up question is empty");
        }
        if (text.length() > MAX_FOLLOW_UP_CHARS) {
            return Optional.of("keep the follow-up under " + MAX_FOLLOW_UP_CHARS + " characters");
        }
        return Optional.empty();
    }

    /**
     * Why a saved question can't be asked now, or empty if it can.
     *
     * @param askedThisSession question ids already used in this interview
     * @param lastAnswered     when this user last answered it, or null
     */
    public static Optional<String> checkQuestion(AgentContext ctx, Question q, Collection<Long> askedThisSession,
                                                 Instant lastAnswered, int repeatMinDays, Instant now) {
        if (q == null) {
            return Optional.of("there is no question with that id");
        }
        if (q.getFlaggedCount() >= 2) {
            return Optional.of("users flagged that question as bad");
        }
        if (askedThisSession.contains(q.getId())
                || (ctx.currentQuestion() != null && q.getId().equals(ctx.currentQuestion().getId()))) {
            return Optional.of("already asked in this interview");
        }
        if (lastAnswered != null && lastAnswered.isAfter(now.minus(Duration.ofDays(repeatMinDays)))) {
            return Optional.of("the candidate answered it less than " + repeatMinDays + " days ago");
        }
        Optional<String> focus = checkFocus(ctx, q.getTopic(), q.getCategory());
        if (focus.isPresent()) {
            return focus;
        }
        if (!allowedDifficulties(ctx).contains(q.getDifficulty())) {
            return Optional.of("difficulty " + q.getDifficulty() + " is not allowed now; use one of "
                    + allowedDifficulties(ctx));
        }
        return Optional.empty();
    }

    /** Why a new question can't be generated for this topic and difficulty, or empty if it can. */
    public static Optional<String> checkGeneration(AgentContext ctx, String topic, Category category,
                                                   String difficulty, List<StackItem> stack) {
        if (topic == null || topic.isBlank()) {
            return Optional.of("topic is required");
        }
        if (category == null) {
            return Optional.of("unknown category");
        }
        if (!allowedDifficulties(ctx).contains(difficulty)) {
            return Optional.of("difficulty must be one of " + allowedDifficulties(ctx));
        }
        Optional<String> focus = checkFocus(ctx, topic, category.slug());
        if (focus.isPresent()) {
            return focus;
        }
        if (category.stackBased()) {
            boolean inStack = stack.stream().anyMatch(s -> s.getTopic().equals(topic));
            if (!inStack && ctx.focusTopic() == null) {
                return Optional.of(topic + " is not in the candidate's stack; call get_user_profile for valid topics");
            }
        } else {
            if (!topic.equals(category.slug())) {
                return Optional.of("for the " + category.slug() + " category the topic must be \"" + category.slug() + "\"");
            }
            Integer weight = ctx.profile() == null ? null : ctx.profile().roleEnum().mix().get(category);
            if ((weight == null || weight == 0) && ctx.focusCategory() == null) {
                return Optional.of(category.slug() + " questions are not part of this role's interview");
            }
        }
        return Optional.empty();
    }

    private static Optional<String> checkFocus(AgentContext ctx, String topic, String categorySlug) {
        if (ctx.focusTopic() != null && !ctx.focusTopic().equals(topic)) {
            return Optional.of("the candidate chose to focus on " + ctx.focusTopic() + "; stay on that topic");
        }
        if (ctx.focusTopic() == null && ctx.focusCategory() != null
                && !Category.fromSlug(ctx.focusCategory()).map(Category::slug).orElse("").equals(categorySlug)) {
            return Optional.of("the candidate chose to focus on " + ctx.focusCategory() + "; stay in that category");
        }
        return Optional.empty();
    }
}
