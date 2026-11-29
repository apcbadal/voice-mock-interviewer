package com.apcbadal.interviewer.evals;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.stereotype.Service;

import com.apcbadal.interviewer.bot.BotMessenger;
import com.apcbadal.interviewer.bot.BotMessenger.Button;
import com.apcbadal.interviewer.domain.Attempt;
import com.apcbadal.interviewer.domain.Question;
import com.apcbadal.interviewer.domain.UserProfile;
import com.apcbadal.interviewer.evals.EvalModel.EvalItem;
import com.apcbadal.interviewer.evals.EvalModel.HumanScores;
import com.apcbadal.interviewer.grading.GradingRequest;
import com.apcbadal.interviewer.profile.ProfileService;
import com.apcbadal.interviewer.repo.AttemptRepository;
import com.apcbadal.interviewer.repo.QuestionRepository;

/**
 * Scoring the golden set in Telegram. /golden shows unscored answers one by one; you reply with four
 * numbers. You can also add one of your own interview answers with the "Add to golden set" button.
 */
@Service
public class GoldenService {

    private static final Pattern SCORES = Pattern.compile(
            "^\\s*(\\d{1,2})[\\s,/]+(\\d{1,2})[\\s,/]+(\\d{1,2})[\\s,/]+(\\d{1,2})\\s*$");

    /** The item a chat is scoring now; {@code chain} = show the next one after saving. */
    private record Pending(long itemId, boolean chain) {
    }

    private final EvalStore store;
    private final BotMessenger bot;
    private final AttemptRepository attempts;
    private final QuestionRepository questions;
    private final ProfileService profiles;
    private final Map<Long, Pending> pending = new ConcurrentHashMap<>();
    private final Map<Long, Set<Long>> skipped = new ConcurrentHashMap<>();

    public GoldenService(EvalStore store, BotMessenger bot, AttemptRepository attempts,
                         QuestionRepository questions, ProfileService profiles) {
        this.store = store;
        this.bot = bot;
        this.attempts = attempts;
        this.questions = questions;
        this.profiles = profiles;
    }

    /** /golden: start or continue scoring. */
    public void start(long chatId) {
        skipped.remove(chatId);
        showNext(chatId);
    }

    public void skip(long chatId) {
        Pending p = pending.remove(chatId);
        if (p != null) {
            skipped.computeIfAbsent(chatId, id -> ConcurrentHashMap.newKeySet()).add(p.itemId());
            if (p.chain()) {
                showNext(chatId);
                return;
            }
        }
        bot.text(chatId, "Skipped.");
    }

    public void stop(long chatId) {
        pending.remove(chatId);
        skipped.remove(chatId);
        int[] c = store.counts();
        bot.text(chatId, "Stopped. %d of %d golden answers are scored. Send /golden to continue.".formatted(c[0], c[1]));
    }

    /** Takes "8 7 9 8" while a chat is scoring. Returns false for anything else, so normal handling continues. */
    public boolean onText(long chatId, String text) {
        Pending p = pending.get(chatId);
        if (p == null) {
            return false;
        }
        Matcher m = SCORES.matcher(text);
        if (!m.matches()) {
            return false;
        }
        int[] s = new int[4];
        for (int i = 0; i < 4; i++) {
            s[i] = Integer.parseInt(m.group(i + 1));
            if (s[i] < 1 || s[i] > 10) {
                bot.text(chatId, "Scores go from 1 to 10. Send four numbers, for example: 8 7 9 8");
                return true;
            }
        }
        store.saveScores(p.itemId(), new HumanScores(s[0], s[1], s[2], s[3]), chatId);
        pending.remove(chatId);
        int[] c = store.counts();
        bot.text(chatId, "Saved: correctness %d, depth %d, clarity %d, overall %d. (%d of %d scored)"
                .formatted(s[0], s[1], s[2], s[3], c[0], c[1]));
        if (p.chain()) {
            showNext(chatId);
        }
        return true;
    }

    /** "⚖️ Add to golden set" under the feedback for one of your answers. */
    public void addFromAttempt(long chatId, long attemptId) {
        Optional<Attempt> found = attempts.findById(attemptId);
        if (found.isEmpty() || found.get().getChatId() != chatId) {
            bot.text(chatId, "I can't find that answer any more.");
            return;
        }
        Attempt a = found.get();
        Question q = questions.findById(a.getQuestionId()).orElse(null);
        if (q == null) {
            bot.text(chatId, "That question no longer exists.");
            return;
        }
        UserProfile profile = profiles.find(chatId).orElse(null);
        String followUp = a.isFollowUp() ? a.getPromptText() : null;
        GradingRequest request = new GradingRequest(
                profile == null ? null : profile.roleEnum().label(),
                profile == null ? null : profile.getLevel(),
                q.categoryEnum(), q.getTopic(), q.getDifficulty(), q.getText(), q.getKeyPoints(),
                followUp, followUp == null ? q.getModelAnswer() : null, a.getTranscript());
        long itemId = store.addFromAttempt(attemptId, request);
        pending.put(chatId, new Pending(itemId, false));
        store.item(itemId).ifPresent(item -> show(chatId, item,
                "Added your answer to the golden set. Score it fresh, as if you hadn't seen the bot's score."));
    }

    private void showNext(long chatId) {
        Optional<EvalItem> next = store.nextUnscored(skipped.getOrDefault(chatId, Set.of()));
        if (next.isEmpty()) {
            pending.remove(chatId);
            int[] c = store.counts();
            bot.buttons(chatId, "Nothing left to score: %d of %d golden answers have your scores.".formatted(c[0], c[1]),
                    List.of(List.of(new Button("▶️ Run the eval now", "evalrun"))));
            return;
        }
        pending.put(chatId, new Pending(next.get().id(), true));
        int[] c = store.counts();
        show(chatId, next.get(), "⚖️ Golden answer · %d of %d scored".formatted(c[0], c[1]));
    }

    private void show(long chatId, EvalItem item, String header) {
        GradingRequest r = item.request();
        StringBuilder sb = new StringBuilder(header).append("\n");
        sb.append(r.role()).append(" · ").append(r.level()).append(" yrs · ").append(r.category().label());
        if (r.difficulty() != null) {
            sb.append(" · ").append(r.difficulty());
        }
        sb.append("\n\nQuestion: ").append(r.question()).append("\n");
        if (r.isFollowUp()) {
            sb.append("\nFollow-up being answered: ").append(r.followUpQuestion()).append("\n");
        }
        sb.append("\nKey points:\n");
        r.keyPoints().forEach(k -> sb.append("• ").append(k).append("\n"));
        sb.append("\nAnswer:\n").append(r.transcript()).append("\n\n");
        sb.append("Reply with four scores from 1 to 10: correctness depth clarity overall, e.g. 8 7 9 8\n");
        sb.append("(correctness: is it right · depth: how much it covers · clarity: easy to follow · "
                + "overall: would it pass at this level)");
        bot.buttons(chatId, sb.toString(), List.of(List.of(
                new Button("Skip", "gskip"), new Button("Stop", "gstop"))));
    }
}
