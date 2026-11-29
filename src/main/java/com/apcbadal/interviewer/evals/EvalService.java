package com.apcbadal.interviewer.evals;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import com.apcbadal.interviewer.bot.BotMessenger;
import com.apcbadal.interviewer.config.InterviewerProperties;
import com.apcbadal.interviewer.evals.EvalMetrics.Stats;
import com.apcbadal.interviewer.evals.EvalModel.Dimension;
import com.apcbadal.interviewer.evals.EvalModel.EvalItem;
import com.apcbadal.interviewer.evals.EvalModel.EvalRun;
import com.apcbadal.interviewer.evals.EvalModel.Thresholds;
import com.apcbadal.interviewer.grading.AnswerGrader;
import com.apcbadal.interviewer.grading.Grade;
import com.apcbadal.interviewer.grading.GraderPrompts;
import com.apcbadal.interviewer.prompt.PromptStore;
import com.apcbadal.interviewer.prompt.PromptVersion;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import jakarta.annotation.PreDestroy;

/**
 * Grades every hand-scored golden answer with a prompt version and checks the grader agrees with you.
 * Runs inside the app, one run at a time, paced to stay under the free tier's tokens-per-minute limit.
 * Every new candidate prompt is evaluated automatically; it goes live only through {@link #promote}.
 */
@Service
public class EvalService {

    private static final Logger log = LoggerFactory.getLogger(EvalService.class);
    private static final int MAX_ATTEMPTS = 3;

    record ItemResult(EvalItem item, Grade grade, String error, long millis) {
        boolean ok() {
            return grade != null;
        }
    }

    private final EvalStore store;
    private final PromptStore prompts;
    private final AnswerGrader grader;
    private final BotMessenger bot;
    private final InterviewerProperties.Evals props;
    private final java.util.Set<Long> admins;
    private final String model;
    private final ObjectMapper json = new ObjectMapper();
    private final ExecutorService runner = Executors.newSingleThreadExecutor(r -> new Thread(r, "eval-runner"));
    private final AtomicBoolean running = new AtomicBoolean(false);

    public EvalService(EvalStore store, PromptStore prompts, AnswerGrader grader, BotMessenger bot,
                       InterviewerProperties props,
                       @Value("${spring.ai.openai.chat.options.model:unknown}") String model) {
        this.store = store;
        this.prompts = prompts;
        this.grader = grader;
        this.bot = bot;
        this.props = props.evals();
        this.admins = props.bot().adminChatIdSet();
        this.model = model;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void cleanUpInterruptedRuns() {
        int n = store.markInterruptedRuns();
        if (n > 0) {
            log.info("Marked {} eval run(s) interrupted by the restart", n);
        }
    }

    @PreDestroy
    void shutdown() {
        runner.shutdownNow();
    }

    public boolean isRunning() {
        return running.get();
    }

    /**
     * Starts an eval in the background. Returns a message for the person who asked.
     *
     * @param version prompt version to evaluate; null = the live one
     */
    public String start(Integer version, String triggeredBy) {
        PromptVersion pv = version == null
                ? prompts.active(PromptVersion.GRADER)
                : prompts.find(PromptVersion.GRADER, version).orElse(null);
        if (pv == null) {
            return "There is no grader prompt v" + version + ". Send /prompts to see the versions.";
        }
        Thresholds t = store.thresholds();
        int[] counts = store.counts();
        if (counts[0] < t.minScoredItems()) {
            return "Only %d of %d golden answers are scored; the eval needs at least %d. Send /golden to score more."
                    .formatted(counts[0], counts[1], t.minScoredItems());
        }
        if (!running.compareAndSet(false, true)) {
            return "An eval is already running. You'll get the report when it finishes.";
        }
        runner.submit(() -> {
            try {
                run(pv, t, triggeredBy);
            } catch (Exception e) {
                log.error("Eval of grader {} failed", pv.label(), e);
                notifyAdmins("📏 Eval of grader " + pv.label() + " stopped with an error: " + e.getMessage());
            } finally {
                running.set(false);
            }
        });
        int minutes = (int) Math.ceil(counts[0] * (props.delayMs() + 5_000) / 60_000.0);
        return "📏 Evaluating grader %s on %d scored answers. This takes about %d minutes; I'll send the report here."
                .formatted(pv.label(), counts[0], minutes);
    }

    /** Every new candidate prompt gets evaluated without anyone asking: the CI step for prompts. */
    @Scheduled(fixedDelayString = "PT15M", initialDelayString = "PT10M")
    public void evaluateNewCandidates() {
        if (!props.autoRun() || running.get()) {
            return;
        }
        List<PromptVersion> pending = prompts.candidatesWithoutEval(PromptVersion.GRADER);
        int[] counts = store.counts();
        if (!pending.isEmpty() && counts[0] >= store.thresholds().minScoredItems()) {
            String msg = start(pending.get(0).version(), "auto");
            notifyAdmins(msg);
        }
    }

    /** Makes a version live. Refused unless its latest eval passed, unless forced. */
    public String promote(int version, boolean force) {
        Optional<PromptVersion> found = prompts.find(PromptVersion.GRADER, version);
        if (found.isEmpty()) {
            return "There is no grader prompt v" + version + ".";
        }
        PromptVersion pv = found.get();
        if (pv.isActive()) {
            return "Grader v" + version + " is already live.";
        }
        Optional<EvalRun> last = store.latestRun(pv.id());
        if (!force) {
            if (last.isEmpty()) {
                return "v" + version + " hasn't been evaluated yet. Send /eval " + version
                        + " first, or /promote " + version + " force to skip the check.";
            }
            if (!"passed".equals(last.get().status())) {
                return "v" + version + "'s latest eval " + last.get().status() + " (run #" + last.get().id()
                        + "). Fix the prompt, or send /promote " + version + " force to make it live anyway.";
            }
        }
        prompts.activate(PromptVersion.GRADER, version);
        return "✅ Grader v" + version + " is live. New answers are graded with it from now on.";
    }

    // ------------------------------------------------------------------ the run

    private void run(PromptVersion pv, Thresholds t, String triggeredBy) throws InterruptedException {
        List<EvalItem> items = store.scoredItems();
        long runId = store.startRun(pv.id(), model, triggeredBy, items.size());
        GraderPrompts p = grader.prompts(pv);
        Instant started = Instant.now();
        log.info("Eval run #{} of grader {} on {} answers", runId, pv.label(), items.size());

        List<ItemResult> results = new ArrayList<>();
        for (int i = 0; i < items.size(); i++) {
            results.add(gradeWithRetry(items.get(i), p));
            if (i < items.size() - 1) {
                Thread.sleep(props.delayMs());
            }
        }

        List<ItemResult> ok = results.stream().filter(ItemResult::ok).toList();
        Map<Dimension, Stats> stats = new LinkedHashMap<>();
        for (Dimension d : Dimension.values()) {
            stats.put(d, EvalMetrics.compute(
                    ok.stream().mapToInt(r -> d.human(r.item().human())).toArray(),
                    ok.stream().mapToInt(r -> d.model(r.grade())).toArray()));
        }

        int failed = results.size() - ok.size();
        List<String> failures = gates(stats, failed, t);
        Optional<EvalRun> baseline = baselineFor(pv, runId);
        baseline.ifPresent(b -> failures.addAll(regressions(stats, b, t)));

        String status = failures.isEmpty() ? "passed" : "failed";
        store.finishRun(runId, status, failed, metricsJson(stats), failures, resultsJson(results));
        notifyAdmins(report(pv, runId, status, stats, failures, results, baseline,
                Duration.between(started, Instant.now())));
    }

    private ItemResult gradeWithRetry(EvalItem item, GraderPrompts p) throws InterruptedException {
        String lastError = null;
        for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
            long start = System.currentTimeMillis();
            try {
                return new ItemResult(item, grader.grade(item.request(), p), null, System.currentTimeMillis() - start);
            } catch (RuntimeException e) {
                lastError = e.getClass().getSimpleName() + ": " + shorten(e.getMessage(), 200);
                if (attempt < MAX_ATTEMPTS) {
                    Thread.sleep(30_000L * attempt);
                }
            }
        }
        return new ItemResult(item, null, lastError, 0);
    }

    /** Compare against the live version's last passed run, so a candidate must not be worse than what's live. */
    private Optional<EvalRun> baselineFor(PromptVersion pv, long runId) {
        PromptVersion live = prompts.active(PromptVersion.GRADER);
        return store.latestPassedRun(live.id(), runId);
    }

    // ------------------------------------------------------------------ gates

    static List<String> gates(Map<Dimension, Stats> stats, int failedCalls, Thresholds t) {
        List<String> failures = new ArrayList<>();
        if (failedCalls > t.maxFailedItems()) {
            failures.add("%d grading calls failed (allowed %d)".formatted(failedCalls, t.maxFailedItems()));
        }
        for (Dimension d : Dimension.values()) {
            Thresholds.Gate gate = t.dimensions().get(d.key());
            Stats s = stats.get(d);
            if (gate == null || s.n() == 0) {
                continue;
            }
            if (gate.maxMae() != null && s.mae() > gate.maxMae()) {
                failures.add(fmt("%s MAE %.2f is above %.2f", d.key(), s.mae(), gate.maxMae()));
            }
            if (gate.minWithinOne() != null && s.withinOne() < gate.minWithinOne()) {
                failures.add(fmt("%s within ±1 is %.0f%%, below %.0f%%", d.key(), s.withinOne() * 100,
                        gate.minWithinOne() * 100));
            }
            if (gate.maxAbsBias() != null && Math.abs(s.bias()) > gate.maxAbsBias()) {
                failures.add(fmt("%s bias %+.2f is beyond ±%.2f (positive = grader too generous)",
                        d.key(), s.bias(), gate.maxAbsBias()));
            }
            if (gate.minPearson() != null && !(s.pearson() >= gate.minPearson())) {
                failures.add(fmt("%s correlation %.2f is below %.2f", d.key(), s.pearson(), gate.minPearson()));
            }
        }
        return failures;
    }

    private List<String> regressions(Map<Dimension, Stats> stats, EvalRun baseline, Thresholds t) {
        List<String> out = new ArrayList<>();
        try {
            JsonNode base = json.readTree(baseline.metricsJson());
            for (Dimension d : Dimension.values()) {
                JsonNode mae = base.path(d.key()).path("mae");
                if (mae.isNumber() && stats.get(d).n() > 0
                        && stats.get(d).mae() > mae.asDouble() + t.baselineTolerance()) {
                    out.add(fmt("%s MAE got worse: %.2f vs %.2f for live v%d (run #%d)", d.key(),
                            stats.get(d).mae(), mae.asDouble(), baseline.promptVersion(), baseline.id()));
                }
            }
        } catch (Exception e) {
            log.warn("Could not read baseline metrics of run #{}: {}", baseline.id(), e.getMessage());
        }
        return out;
    }

    // ------------------------------------------------------------------ output

    /** jsonb can't hold NaN, so a missing correlation is stored as null. */
    private static Map<String, Map<String, Object>> metricsJson(Map<Dimension, Stats> stats) {
        Map<String, Map<String, Object>> out = new LinkedHashMap<>();
        stats.forEach((d, s) -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("n", s.n());
            m.put("mae", num(s.mae()));
            m.put("withinOne", num(s.withinOne()));
            m.put("exact", num(s.exact()));
            m.put("bias", num(s.bias()));
            m.put("pearson", num(s.pearson()));
            out.put(d.key(), m);
        });
        return out;
    }

    private static List<Map<String, Object>> resultsJson(List<ItemResult> results) {
        List<Map<String, Object>> rows = new ArrayList<>();
        for (ItemResult r : results) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("itemId", r.item().id());
            row.put("slug", r.item().slug());
            row.put("human", r.item().human());
            row.put("model", r.grade());
            row.put("error", r.error());
            row.put("millis", r.millis());
            rows.add(row);
        }
        return rows;
    }

    private String report(PromptVersion pv, long runId, String status, Map<Dimension, Stats> stats,
                          List<String> failures, List<ItemResult> results, Optional<EvalRun> baseline,
                          Duration took) {
        long failedCalls = results.stream().filter(r -> !r.ok()).count();
        StringBuilder sb = new StringBuilder();
        sb.append("📏 Eval of grader ").append(pv.label()).append(": ")
                .append("passed".equals(status) ? "PASS ✅" : "FAIL ❌").append("\n");
        sb.append(results.size() - failedCalls).append(" answers graded in ").append(Math.max(1, took.toMinutes()))
                .append(" min · ").append(model).append(" · run #").append(runId).append("\n");
        if (failedCalls > 0) {
            sb.append(failedCalls).append(" grading call(s) failed\n");
        }
        sb.append("\nAgreement with your scores (bias > 0: grader more generous than you)\n");
        stats.forEach((d, s) -> sb.append(fmt("%-11s MAE %.2f · ±1 %.0f%% · bias %+.2f · r %s%n", d.key(),
                s.mae(), s.withinOne() * 100, s.bias(), Double.isNaN(s.pearson()) ? "n/a" : fmt("%.2f", s.pearson()))));
        baseline.ifPresent(b -> sb.append("\nCompared with live v").append(b.promptVersion()).append(" (run #")
                .append(b.id()).append(")\n"));

        if (!failures.isEmpty()) {
            sb.append("\nFailed checks:\n");
            failures.forEach(f -> sb.append("• ").append(f).append("\n"));
        }

        sb.append("\nBiggest gaps on overall (you → grader):\n");
        results.stream().filter(ItemResult::ok)
                .sorted(Comparator.comparingInt((ItemResult r) ->
                        -Math.abs(r.grade().overall() - r.item().human().overall())))
                .limit(5)
                .forEach(r -> sb.append("• ").append(r.item().slug()).append(": ")
                        .append(r.item().human().overall()).append(" → ").append(r.grade().overall())
                        .append(". ").append(shorten(r.grade().feedback(), 140)).append("\n"));

        if (!pv.isActive()) {
            sb.append("\n").append("passed".equals(status)
                    ? "Send /promote " + pv.version() + " to make v" + pv.version() + " live."
                    : "Fix the prompt and upload it again, or send /promote " + pv.version() + " force.");
        }
        return sb.toString();
    }

    private void notifyAdmins(String text) {
        admins.forEach(id -> bot.text(id, text));
    }

    private static Double num(double v) {
        return Double.isNaN(v) ? null : Math.round(v * 1000) / 1000.0;
    }

    private static String fmt(String pattern, Object... args) {
        return String.format(Locale.ROOT, pattern, args);
    }

    private static String shorten(String s, int max) {
        if (s == null) {
            return "";
        }
        String one = s.replace('\n', ' ');
        return one.length() <= max ? one : one.substring(0, max) + "…";
    }
}
