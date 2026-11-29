package com.apcbadal.interviewer.interview;

import java.time.Duration;
import java.time.Instant;
import java.util.Set;

import org.springframework.stereotype.Component;

import com.apcbadal.interviewer.bot.BotMessenger;
import com.apcbadal.interviewer.config.InterviewerProperties;
import com.apcbadal.interviewer.repo.AttemptRepository;
import com.apcbadal.interviewer.tutor.TutorRepository;

/**
 * One daily budget per user (rolling 24 h) shared by graded answers and tutor questions,
 * so friends can't exhaust the shared LLM quota. Admin chat ids are exempt.
 */
@Component
public class UsageLimiter {

    private final AttemptRepository attempts;
    private final TutorRepository tutor;
    private final BotMessenger bot;
    private final int limit;
    private final Set<Long> admins;

    public UsageLimiter(AttemptRepository attempts, TutorRepository tutor, BotMessenger bot,
                        InterviewerProperties props) {
        this.attempts = attempts;
        this.tutor = tutor;
        this.bot = bot;
        this.limit = props.bot().dailyAnswerLimit();
        this.admins = props.bot().adminChatIdSet();
    }

    /** AI replies left in the rolling 24 h window (Integer.MAX_VALUE for admins). */
    public int remaining(long chatId) {
        if (admins.contains(chatId)) {
            return Integer.MAX_VALUE;
        }
        Instant since = Instant.now().minus(Duration.ofHours(24));
        long used = attempts.countByChatIdAndCreatedAtAfter(chatId, since)
                + tutor.countByChatIdAndCreatedAtAfter(chatId, since);
        return (int) Math.max(0, limit - used);
    }

    /** @return true (and tells the user) if they have used today's budget */
    public boolean overLimit(long chatId) {
        if (admins.contains(chatId)) {
            return false;
        }
        Instant since = Instant.now().minus(Duration.ofHours(24));
        long used = attempts.countByChatIdAndCreatedAtAfter(chatId, since)
                + tutor.countByChatIdAndCreatedAtAfter(chatId, since);
        if (used >= limit) {
            bot.text(chatId, "You've used today's limit of " + limit + " AI replies (graded answers + questions). "
                    + "It resets on a rolling 24-hour basis. See you tomorrow!");
            return true;
        }
        return false;
    }
}
