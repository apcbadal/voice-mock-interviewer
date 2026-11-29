package com.apcbadal.interviewer.interview;

import java.nio.file.Path;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import com.apcbadal.interviewer.agent.AgentContext;
import com.apcbadal.interviewer.agent.AgentDecision;
import com.apcbadal.interviewer.agent.AgentExplainer;
import com.apcbadal.interviewer.agent.AgentTraceStore;
import com.apcbadal.interviewer.agent.InterviewerAgent;
import com.apcbadal.interviewer.audio.AudioConverter;
import com.apcbadal.interviewer.bot.BotMessenger;
import com.apcbadal.interviewer.bot.BotMessenger.Button;
import com.apcbadal.interviewer.config.InterviewerProperties;
import com.apcbadal.interviewer.domain.Attempt;
import com.apcbadal.interviewer.domain.Category;
import com.apcbadal.interviewer.domain.InterviewSession;
import com.apcbadal.interviewer.domain.Question;
import com.apcbadal.interviewer.domain.SessionState;
import com.apcbadal.interviewer.domain.UserProfile;
import com.apcbadal.interviewer.grading.AnswerGrader;
import com.apcbadal.interviewer.grading.Grade;
import com.apcbadal.interviewer.grading.GradingRequest;
import com.apcbadal.interviewer.grading.SpeechMetrics;
import com.apcbadal.interviewer.profile.ProfileService;
import com.apcbadal.interviewer.profile.StackCatalog;
import com.apcbadal.interviewer.profile.TopicNormalizer;
import com.apcbadal.interviewer.profile.TopicNormalizer.Topic;
import com.apcbadal.interviewer.repo.AttemptRepository;
import com.apcbadal.interviewer.repo.QuestionRepository;
import com.apcbadal.interviewer.repo.SessionRepository;
import com.apcbadal.interviewer.stt.SpeechToText;
import com.apcbadal.interviewer.tutor.TutorService;

/**
 * Interview flow per chat:
 * /interview or /focus -> question (text + voice) -> voice answer -> transcribe -> grade -> feedback
 * -> optional follow-up -> next question ... -> summary.
 */
@Service
public class InterviewService {

    private static final Logger log = LoggerFactory.getLogger(InterviewService.class);
    /** Greetings and thanks get the help hint instead of an LLM call. */
    private static final java.util.regex.Pattern SMALL_TALK = java.util.regex.Pattern.compile(
            "(?i)(hi+|hello|hey|hii+|thanks?|thank you|ok(ay)?|cool|bye|good (morning|night|evening))[.! ]*");

    private final SessionRepository sessions;
    private final AttemptRepository attempts;
    private final QuestionRepository questions;
    private final QuestionPicker picker;
    private final AnswerGrader grader;
    private final SpeechToText stt;
    private final AudioConverter audio;
    private final BotMessenger bot;
    private final ProfileService profiles;
    private final TopicNormalizer normalizer;
    private final UsageLimiter limiter;
    private final TutorService tutor;
    private final InterviewerProperties.Bot props;
    private final Set<Long> adminChats;
    private final InterviewerAgent agent;
    private final AgentTraceStore agentTraces;

    public InterviewService(SessionRepository sessions, AttemptRepository attempts, QuestionRepository questions,
                            QuestionPicker picker, AnswerGrader grader, SpeechToText stt, AudioConverter audio,
                            BotMessenger bot, ProfileService profiles, TopicNormalizer normalizer,
                            UsageLimiter limiter, TutorService tutor, InterviewerProperties props,
                            InterviewerAgent agent, AgentTraceStore agentTraces) {
        this.agent = agent;
        this.agentTraces = agentTraces;
        this.sessions = sessions;
        this.attempts = attempts;
        this.questions = questions;
        this.picker = picker;
        this.grader = grader;
        this.stt = stt;
        this.audio = audio;
        this.bot = bot;
        this.profiles = profiles;
        this.normalizer = normalizer;
        this.limiter = limiter;
        this.tutor = tutor;
        this.props = props.bot();
        this.adminChats = props.bot().adminChatIdSet();
    }

    // ---------------------------------------------------------------- commands

    public void help(long chatId) {
        bot.text(chatId, """
                🎙️ Voice mock interviewer

                /interview — mixed interview from your profile (you pick 1–50 questions)
                /focus system-design — one area: algorithms, design, architecture, product, behavioral…
                /focus kafka — any technology, even if it isn't in your stack
                /profile — your role, level and stack
                /stack add kafka secondary — add or re-rank technologies
                /level 5-8 — years of experience
                /name — change the name I call you
                /topics · /stats · /why · /skip · /stop · /setup
                /deleteme — permanently delete your data

                Answer with a voice note, like a real interview. Typed answers work too.

                ❓ Ask me anything: outside an interview just type or say your question;
                during an interview use /ask How does Kafka keep message order?
                After each score, tap 💡 Ideal answer to hear what a strong answer sounds like.
                """);
    }

    static final int MAX_QUESTIONS = 50;
    private static final List<Integer> COUNT_CHIPS = List.of(5, 10, 15, 25, 30, 40, 50);

    /**
     * Step 1 of starting: validate the focus, then ask how many questions (chips 5–50 or a custom number).
     * @param focusArg null for a mixed interview, or a category / technology
     */
    public void startInterview(long chatId, String focusArg) {
        Optional<UserProfile> maybe = profiles.find(chatId).filter(UserProfile::isOnboarded);
        if (maybe.isEmpty()) {
            bot.text(chatId, "Let's set up your profile first so the questions match your stack.");
            return;
        }
        if (limiter.overLimit(chatId)) {
            return;
        }
        String focus = null; // stored as "cat:<slug>" or "topic:<slug>:<category>"
        if (focusArg != null && !focusArg.isBlank()) {
            Optional<Category> category = Category.fromSlug(focusArg);
            if (category.isPresent()) {
                focus = "cat:" + category.get().slug();
            } else {
                Optional<Topic> topic = normalizer.normalize(focusArg, null);
                if (topic.isEmpty()) {
                    bot.text(chatId, "I don't know \"" + focusArg + "\". Try /topics for ideas.");
                    return;
                }
                focus = "topic:" + topic.get().slug() + ":" + topic.get().category().slug();
            }
        }
        UserProfile p = maybe.get();
        p.setPendingFocus(focus);
        p.setAwaitingInput(null);
        profiles.save(p);

        int usual = p.getDefaultQuestionCount();
        List<Button> chips = COUNT_CHIPS.stream()
                .map(n -> new Button(n == usual ? "✓ " + n : String.valueOf(n), "cnt:" + n))
                .toList();
        List<List<Button>> rows = List.of(chips.subList(0, 4), chips.subList(4, 7),
                List.of(new Button("✏️ Custom (1–50)", "cnt:custom")));
        bot.buttons(chatId, "How many questions this time? (✓ = your usual)", rows);
    }

    /** Step 2: a count chip was tapped. */
    public void onCountChosen(long chatId, String value) {
        Optional<UserProfile> maybe = profiles.find(chatId);
        if (maybe.isEmpty()) {
            return;
        }
        if ("custom".equals(value)) {
            UserProfile p = maybe.get();
            p.setAwaitingInput("count");
            profiles.save(p);
            bot.text(chatId, "Type a number from 1 to " + MAX_QUESTIONS + ":");
            return;
        }
        try {
            beginInterview(chatId, Integer.parseInt(value));
        } catch (NumberFormatException e) {
            bot.text(chatId, "Pick one of the buttons, or type a number from 1 to " + MAX_QUESTIONS + ".");
        }
    }

    /** Step 2 (custom): the user typed a number. @return true if the text was consumed. */
    public boolean onTypedCount(long chatId, String text) {
        Optional<UserProfile> maybe = profiles.find(chatId).filter(p -> "count".equals(p.getAwaitingInput()));
        if (maybe.isEmpty()) {
            return false;
        }
        int n;
        try {
            n = Integer.parseInt(text.trim());
        } catch (NumberFormatException e) {
            bot.text(chatId, "Please type just a number from 1 to " + MAX_QUESTIONS + ".");
            return true;
        }
        if (n < 1 || n > MAX_QUESTIONS) {
            bot.text(chatId, "Choose between 1 and " + MAX_QUESTIONS + ".");
            return true;
        }
        UserProfile p = maybe.get();
        p.setAwaitingInput(null);
        profiles.save(p);
        beginInterview(chatId, n);
        return true;
    }

    private void beginInterview(long chatId, int requested) {
        Optional<UserProfile> maybe = profiles.find(chatId);
        if (maybe.isEmpty()) {
            return;
        }
        UserProfile p = maybe.get();
        int n = Math.max(1, Math.min(MAX_QUESTIONS, requested));
        int remaining = limiter.remaining(chatId);
        if (remaining <= 0) {
            limiter.overLimit(chatId);
            return;
        }
        String capNote = "";
        if (n > remaining) {
            capNote = "\n(You have " + remaining + " AI replies left today, so I've set it to " + remaining + ".)";
            n = remaining;
        }

        Category focusCategory = null;
        String focusTopic = null;
        String focus = p.getPendingFocus();
        if (focus != null && focus.startsWith("cat:")) {
            focusCategory = Category.fromSlug(focus.substring(4)).orElse(null);
        } else if (focus != null && focus.startsWith("topic:")) {
            String[] parts = focus.split(":", 3);
            focusTopic = parts[1];
            focusCategory = Category.fromSlug(parts.length > 2 ? parts[2] : null).orElse(Category.TECH_STACK);
        }
        p.setDefaultQuestionCount(requested);
        p.setPendingFocus(null);
        profiles.save(p);

        activeSession(chatId).ifPresent(old -> {
            old.finish();
            sessions.save(old);
        });
        String startRung = DifficultyLadder.start(p.getLevel());
        InterviewSession session = sessions.save(
                new InterviewSession(chatId, focusTopic, focusCategory, n, startRung));
        bot.text(chatId, "Starting a " + session.focusLabel() + " interview: " + n + " question" + (n == 1 ? "" : "s")
                + ". I'll start " + startRung + " and adjust to how you answer. /stop ends it any time." + capNote);
        askNext(session);
    }

    public void skip(long chatId) {
        activeSession(chatId).ifPresentOrElse(
                s -> {
                    bot.text(chatId, "Skipped.");
                    askNext(s);
                },
                () -> bot.text(chatId, "No interview running. Send /interview to start."));
    }

    public void stop(long chatId) {
        activeSession(chatId).ifPresentOrElse(this::finish,
                () -> bot.text(chatId, "No interview running."));
    }

    /** A user tapped 👎 under a question: flag it and move on. Questions flagged twice are never asked again. */
    public void flag(long chatId, long questionId) {
        questions.findById(questionId).ifPresent(q -> {
            q.flag();
            questions.save(q);
        });
        activeSession(chatId)
                .filter(s -> s.getCurrentQuestion() != null && s.getCurrentQuestion().getId() == questionId)
                .ifPresent(s -> {
                    bot.text(chatId, "Thanks, noted. Here's a different one.");
                    askNext(s);
                });
    }

    public void topics(long chatId) {
        String categories = Arrays.stream(Category.values())
                .filter(c -> !c.stackBased())
                .map(c -> "• /focus " + c.slug() + " — " + c.label())
                .collect(Collectors.joining("\n"));
        String stack = profiles.stackOf(chatId).stream()
                .map(s -> "• /focus " + s.getTopic())
                .collect(Collectors.joining("\n"));
        bot.text(chatId, "Areas:\n" + categories
                + (stack.isBlank() ? "" : "\n\nYour stack:\n" + stack)
                + "\n\nAny other technology works too, e.g. /focus graphql");
    }

    public void stats(long chatId) {
        List<Object[]> rows = attempts.topicStats(chatId);
        if (rows.isEmpty()) {
            bot.text(chatId, "No answers yet. Send /interview to start.");
            return;
        }
        Map<String, StringBuilder> byCategory = new TreeMap<>();
        for (Object[] r : rows) {
            String category = r[0] == null ? "other" : Category.fromSlug((String) r[0]).map(Category::label).orElse((String) r[0]);
            byCategory.computeIfAbsent(category, k -> new StringBuilder())
                    .append("  %s — avg %.1f/10 (%d)\n".formatted(r[1], ((Number) r[2]).doubleValue(), r[3]));
        }
        StringBuilder sb = new StringBuilder("Your scores (weakest first within each area):\n");
        byCategory.forEach((k, v) -> sb.append("\n").append(k).append("\n").append(v));
        bot.text(chatId, sb.toString());
    }

    // ---------------------------------------------------------------- answers

    /** A voice note: the answer to the pending question, or (outside an interview) a question for the tutor. */
    public void onVoiceAnswer(long chatId, String fileId, Integer durationSec) {
        Optional<InterviewSession> active = activeSession(chatId);
        boolean inInterview = active.isPresent() && active.get().getCurrentQuestion() != null;
        if (inInterview && active.get().getState() == SessionState.GRADING) {
            bot.text(chatId, "Still grading your last answer, one moment…");
            return;
        }
        if (limiter.overLimit(chatId)) {
            return;
        }
        InterviewSession session = inInterview ? markGrading(active.get()) : null;
        bot.text(chatId, "🎧 Got it, transcribing…");

        Path oga = null;
        Path wav = null;
        try {
            oga = bot.download(fileId);
            wav = audio.toWhisperWav(oga);
            String transcript = stt.transcribe(wav);
            if (transcript.isBlank()) {
                bot.text(chatId, "I couldn't hear anything in that. Try again a little closer to the mic.");
                if (session != null) {
                    resetToAwaiting(session);
                }
                return;
            }
            if (session == null) {
                bot.text(chatId, "📝 You asked:\n" + transcript);
                tutor.ask(chatId, transcript);
                return;
            }
            bot.text(chatId, "📝 You said:\n" + transcript);
            gradeAndContinue(session, transcript, durationSec);
        } catch (Exception e) {
            log.error("Voice message failed", e);
            bot.text(chatId, "Something went wrong processing that voice note (" + e.getClass().getSimpleName()
                    + "). Send it again, or type it.");
            if (session != null) {
                resetToAwaiting(session);
            }
        } finally {
            BotMessenger.deleteQuietly(oga);
            BotMessenger.deleteQuietly(wav);
        }
    }

    /** Typed text: the answer to the pending question, or (outside an interview) a question for the tutor. */
    public void onTextAnswer(long chatId, String text) {
        Optional<InterviewSession> active = activeSession(chatId);
        if (active.isEmpty() || active.get().getCurrentQuestion() == null) {
            if (SMALL_TALK.matcher(text.trim()).matches()) {
                bot.text(chatId, "Hi! Send /interview to practise, or just ask me any interview question. /help shows everything.");
                return;
            }
            tutor.ask(chatId, text);
            return;
        }
        if (active.get().getState() == SessionState.GRADING) {
            bot.text(chatId, "Still grading your last answer, one moment…");
            return;
        }
        if (limiter.overLimit(chatId)) {
            return;
        }
        InterviewSession session = markGrading(active.get());
        try {
            gradeAndContinue(session, text, null);
        } catch (Exception e) {
            log.error("Text answer failed", e);
            bot.text(chatId, "Grading failed (" + e.getClass().getSimpleName() + "). Try sending it again.");
            resetToAwaiting(session);
        }
    }

    private void gradeAndContinue(InterviewSession session, String transcript, Integer durationSec) {
        long chatId = session.getChatId();
        UserProfile profile = profiles.find(chatId).orElse(null);
        AnswerGrader.Graded graded = grader.grade(GradingRequest.from(session, profile, transcript));
        Grade grade = graded.grade();
        cacheModelAnswer(session, grade);

        Attempt attempt = new Attempt(session, transcript, durationSec);
        attempt.applyGrade(grade, graded.promptVersion());
        int fillers = SpeechMetrics.fillerCount(transcript);
        Integer wpm = SpeechMetrics.wordsPerMinute(transcript, durationSec);
        attempt.applySpeechMetrics(fillers, wpm);
        attempt = attempts.save(attempt);

        List<Button> row = new java.util.ArrayList<>(List.of(
                new Button("💡 Ideal answer", "model:" + session.getCurrentQuestion().getId())));
        if (adminChats.contains(chatId)) {
            // only admins build the golden set; their real answers are the best eval material
            row.add(new Button("⚖️ Add to golden set", "gold:" + attempt.getId()));
        }
        bot.buttons(chatId, formatFeedback(grade, fillers, wpm), List.of(row));

        if (agentDecides(session, profile, grade, attempt)) {
            return;
        }
        // Rule-based path: used when the agent is off or failed, and for the last question.
        if (session.getFollowUpText() == null) {
            session.setDifficulty(DifficultyLadder.next(session.getDifficulty(),
                    profile == null ? null : profile.getLevel(), grade.overall()));
        }

        boolean canFollowUp = session.getFollowUpText() == null
                && session.getFollowUpsAsked() < props.maxFollowUps()
                && grade.hasFollowUp();
        if (canFollowUp) {
            session.askFollowUp(grade.followUpQuestion());
            sessions.save(session);
            bot.textAndVoice(chatId, "↪️ Follow-up:", grade.followUpQuestion(), null);
        } else {
            askNext(session);
        }
    }

    // ---------------------------------------------------------------- flow helpers

    private void askNext(InterviewSession session) {
        if (session.getQuestionsAsked() >= session.getTotalQuestions()) {
            finish(session);
            return;
        }
        UserProfile profile = profiles.find(session.getChatId()).orElse(null);
        if (profile == null) {
            bot.text(session.getChatId(), "Your profile is missing. Send /setup.");
            return;
        }
        Topic focus = null;
        if (session.getTopic() != null) {
            Category c = Category.fromSlug(session.getFocusCategory()).orElse(Category.TECH_STACK);
            String slug = session.getTopic();
            String label = StackCatalog.bySlug(slug).map(StackCatalog.Tech::label).orElse(slug.replace('-', ' '));
            focus = new Topic(slug, label, c);
        }

        Optional<Question> next;
        try {
            next = picker.next(session, profile, focus);
        } catch (Exception e) {
            log.error("Picking a question failed", e);
            next = Optional.empty();
        }
        if (next.isEmpty()) {
            bot.text(session.getChatId(), "I couldn't get a new question right now (the question generator may be "
                    + "rate-limited). Try /skip in a minute, or /stop.");
            session.setState(SessionState.AWAITING_ANSWER);
            sessions.save(session);
            return;
        }
        present(session, next.get(), null);
    }

    /** Sends a question (text + voice) and records it on the session. */
    private void present(InterviewSession session, Question q, String note) {
        boolean revision = attempts.existsByChatIdAndQuestionId(session.getChatId(), q.getId());
        session.askQuestion(q);
        sessions.save(session);

        String header = "Q%d/%d · %s · %s · %s%s".formatted(
                session.getQuestionsAsked(), session.getTotalQuestions(),
                q.categoryEnum().label(), q.getTopic(), q.getDifficulty(),
                revision ? " · 🔁 revision" : "");
        if (note != null && !note.isBlank()) {
            header = "🧭 " + note.trim() + "\n\n" + header;
        }
        List<List<Button>> buttons = List.of(List.of(
                new Button("⏭ Skip", "skip"),
                new Button("👎 Bad question", "flag:" + q.getId())));
        bot.textAndVoice(session.getChatId(), header, q.getText(), buttons);
    }

    private void finish(InterviewSession session) {
        session.finish();
        sessions.save(session);

        List<Attempt> done = attempts.findBySessionIdOrderByIdAsc(session.getId());
        if (done.isEmpty()) {
            bot.text(session.getChatId(), "Interview ended. No answers recorded this time.");
            return;
        }
        double avg = done.stream().mapToInt(Attempt::getOverall).average().orElse(0);
        int fillers = done.stream().mapToInt(Attempt::getFillerCount).sum();
        Attempt best = done.stream().max((a, b) -> Integer.compare(a.getOverall(), b.getOverall())).orElseThrow();
        Attempt worst = done.stream().min((a, b) -> Integer.compare(a.getOverall(), b.getOverall())).orElseThrow();

        Set<String> missed = new LinkedHashSet<>();
        done.forEach(a -> missed.addAll(a.getMissedPoints() == null ? List.of() : a.getMissedPoints()));
        String revise = missed.stream().limit(6).map(m -> "• " + m).collect(Collectors.joining("\n"));

        bot.text(session.getChatId(), """
                🏁 Interview done

                Average score: %.1f/10 over %d answers
                Strongest: %s (%d/10)
                Weakest: %s (%d/10)
                Filler words: %d in total

                Revise these:
                %s

                Send /interview for another round, /focus <topic> to drill one area, or /stats for your trend.
                """.formatted(avg, done.size(), best.getTopic(), best.getOverall(),
                worst.getTopic(), worst.getOverall(), fillers, revise.isBlank() ? "• nothing major, nice" : revise));
    }

    private String formatFeedback(Grade g, int fillers, Integer wpm) {
        StringBuilder sb = new StringBuilder();
        sb.append("📊 Score: ").append(g.overall()).append("/10")
                .append("  (correctness ").append(g.correctness())
                .append(", depth ").append(g.depth())
                .append(", clarity ").append(g.clarity()).append(")\n\n");
        sb.append(g.feedback()).append("\n");
        if (!g.missedPoints().isEmpty()) {
            sb.append("\nMissed:\n");
            g.missedPoints().forEach(m -> sb.append("• ").append(m).append("\n"));
        }
        sb.append("\nFillers: ").append(fillers);
        if (wpm != null) {
            sb.append(" · Pace: ").append(wpm).append(" wpm (").append(SpeechMetrics.paceHint(wpm)).append(")");
        }
        return sb.toString();
    }

    /**
     * Lets the interviewer agent choose the next step. Returns false when the rules should decide instead:
     * agent off, last question of the interview (only a rule-based follow-up or the summary is left),
     * or the agent failed in any way.
     */
    private boolean agentDecides(InterviewSession session, UserProfile profile, Grade grade, Attempt attempt) {
        if (!agent.enabled() || profile == null || session.getQuestionsAsked() >= session.getTotalQuestions()) {
            return false;
        }
        AgentContext ctx = new AgentContext(session.getChatId(), session.getId(), attempt.getId(), profile,
                session.getCurrentQuestion(), session.getFollowUpText(), session.getFollowUpsAsked(),
                props.maxFollowUps(), session.getQuestionsAsked(), session.getTotalQuestions(),
                session.getDifficulty() != null ? session.getDifficulty() : DifficultyLadder.start(profile.getLevel()),
                session.getTopic(), session.getFocusCategory(), grade,
                attempts.findBySessionIdOrderByIdAsc(session.getId()));
        Optional<AgentDecision> decision = agent.decide(ctx);
        if (decision.isEmpty()) {
            return false;
        }
        AgentDecision d = decision.get();
        if (d.kind() == AgentDecision.Kind.FOLLOW_UP) {
            session.askFollowUp(d.followUp());
            sessions.save(session);
            bot.textAndVoice(session.getChatId(), "↪️ Follow-up:", d.followUp(), null);
        } else {
            session.setDifficulty(d.question().getDifficulty());
            present(session, d.question(), d.noteToCandidate());
        }
        return true;
    }

    /** /why: how the last step was chosen. */
    public void why(long chatId) {
        Optional<AgentTraceStore.Trace> t = agentTraces.latest(chatId);
        if (t.isEmpty()) {
            bot.text(chatId, "No interviewer decisions yet. The first question of each interview is picked by rules; "
                    + "after you answer, the interviewer agent decides what comes next.");
            return;
        }
        bot.text(chatId, AgentExplainer.explain(t.get()));
    }

    /**
     * The grader writes a model answer when the question has none cached. Saving it means the
     * "Ideal answer" button answers instantly and later gradings of this question skip that work.
     */
    private void cacheModelAnswer(InterviewSession session, Grade grade) {
        Question q = session.getCurrentQuestion();
        if (session.getFollowUpText() != null || !grade.hasModelAnswer() || q.getModelAnswer() != null) {
            return;
        }
        q.setModelAnswer(grade.modelAnswer());
        questions.save(q);
    }

    private Optional<InterviewSession> activeSession(long chatId) {
        return sessions.findFirstByChatIdAndStateNotOrderByIdDesc(chatId, SessionState.FINISHED);
    }

    private InterviewSession markGrading(InterviewSession s) {
        s.setState(SessionState.GRADING);
        return sessions.save(s);
    }

    private void resetToAwaiting(InterviewSession s) {
        s.setState(SessionState.AWAITING_ANSWER);
        sessions.save(s);
    }
}
