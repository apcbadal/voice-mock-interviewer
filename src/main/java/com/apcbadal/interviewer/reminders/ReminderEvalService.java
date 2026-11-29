package com.apcbadal.interviewer.reminders;

import java.time.DayOfWeek;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import com.apcbadal.interviewer.bot.BotMessenger;
import com.apcbadal.interviewer.config.InterviewerProperties;
import com.apcbadal.interviewer.evals.EvalStore;
import com.apcbadal.interviewer.prompt.PromptVersion;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import jakarta.annotation.PreDestroy;

/**
 * Checks the reminder agent against reminder_eval_cases (English and Hinglish, jsonb). Each case runs
 * the real model with dry-run tools: the calls are compared with the expected ones and nothing is saved.
 * A run at or above the gate (95% by default) switches plain-language reminders on for everyone.
 * Runs go into eval_runs with the other evals.
 */
@Service
public class ReminderEvalService {

    private static final Logger log = LoggerFactory.getLogger(ReminderEvalService.class);
    /** Read-only tools: an extra list_reminders next to a real action isn't counted as wrong. */
    private static final String LIST = "list_reminders";

    public record Case(String slug, String lang, String message, String contextJson, String expectedJson) {
    }

    public record CaseResult(String slug, String lang, boolean correct, List<Map<String, Object>> expected,
                             List<Map<String, Object>> actual, String error) {
    }

    private final JdbcTemplate jdbc;
    private final ReminderAgent agent;
    private final EvalStore evals;
    private final ReminderGate gate;
    private final BotMessenger bot;
    private final InterviewerProperties.Reminders props;
    private final ObjectMapper json = new ObjectMapper();
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> new Thread(r, "reminder-eval"));
    private final AtomicBoolean running = new AtomicBoolean();

    public ReminderEvalService(JdbcTemplate jdbc, ReminderAgent agent, EvalStore evals, ReminderGate gate,
                               BotMessenger bot, InterviewerProperties props) {
        this.jdbc = jdbc;
        this.agent = agent;
        this.evals = evals;
        this.gate = gate;
        this.bot = bot;
        this.props = props.reminders();
    }

    @PreDestroy
    void shutdown() {
        worker.shutdownNow();
    }

    /** /evalreminders: starts a run in the background and reports to the admin chat. */
    public String start(long adminChat) {
        if (!agent.enabled()) {
            return "The agent has no API key (AGENT_API_KEY / LLM_API_KEY), so there is nothing to evaluate.";
        }
        if (!running.compareAndSet(false, true)) {
            return "A reminder eval is already running.";
        }
        List<Case> cases = cases();
        worker.submit(() -> {
            try {
                bot.text(adminChat, report(run(cases, "admin:" + adminChat)));
            } catch (Exception e) {
                log.error("Reminder eval failed", e);
                bot.text(adminChat, "Reminder eval failed: " + e.getMessage());
            } finally {
                running.set(false);
            }
        });
        long seconds = cases.size() * Math.max(props.evalDelayMs(), 1000) / 1000;
        return "Running " + cases.size() + " reminder cases against " + agent.modelName() + ". About " + (seconds / 60 + 1)
                + " min; I'll post the result here.";
    }

    public record Summary(long runId, int total, int correct, double accuracy, boolean passed, boolean gateOpened,
                          List<CaseResult> failures, Map<String, double[]> byLang) {
    }

    Summary run(List<Case> cases, String triggeredBy) throws InterruptedException {
        PromptVersion prompt = agent.prompt();
        long runId = evals.startRun(prompt.id(), agent.modelName(), triggeredBy, cases.size());
        List<CaseResult> results = new ArrayList<>();
        for (Case c : cases) {
            results.add(runCase(c));
            Thread.sleep(props.evalDelayMs());
        }
        int correct = (int) results.stream().filter(CaseResult::correct).count();
        double accuracy = cases.isEmpty() ? 0 : (double) correct / cases.size();
        boolean passed = !cases.isEmpty() && accuracy >= gate.minAccuracy();
        Map<String, double[]> byLang = new LinkedHashMap<>();
        for (CaseResult r : results) {
            double[] a = byLang.computeIfAbsent(r.lang(), k -> new double[2]);
            a[0] += r.correct() ? 1 : 0;
            a[1] += 1;
        }
        Map<String, Object> metrics = new LinkedHashMap<>();
        metrics.put("kind", "reminders");
        metrics.put("accuracy", accuracy);
        metrics.put("correct", correct);
        metrics.put("total", cases.size());
        metrics.put("gate", gate.minAccuracy());
        Map<String, Object> langs = new LinkedHashMap<>();
        byLang.forEach((k, v) -> langs.put(k, Map.of("correct", (int) v[0], "total", (int) v[1])));
        metrics.put("byLang", langs);
        List<CaseResult> failures = results.stream().filter(r -> !r.correct()).toList();
        evals.finishRun(runId, passed ? "passed" : "failed", failures.size(), metrics, failures, results);
        boolean opened = false;
        if (passed && !gate.open()) {
            gate.openAfter(runId, accuracy);
            opened = true;
        }
        log.info("Reminder eval #{}: {}/{} correct", runId, correct, cases.size());
        return new Summary(runId, cases.size(), correct, accuracy, passed, opened, failures, byLang);
    }

    CaseResult runCase(Case c) {
        List<Map<String, Object>> expected = parseList(c.expectedJson());
        try {
            JsonNode ctx = json.readTree(c.contextJson() == null ? "{}" : c.contextJson());
            ZonedDateTime now = LocalDateTime.parse(ctx.path("now").asText("2026-11-25T10:00"))
                    .atZone(ReminderSettings.DEFAULT_ZONE);
            ReminderSettings settings = ReminderSettings.defaults(0);
            ReminderTools tools = new ReminderTools(settings, now, schedule(ctx.path("schedule")));
            ReminderAgent.Run run = agent.run(c.message(), tools, now);
            List<Map<String, Object>> actual = tools.calls().stream()
                    .filter(ReminderTools.Call::countsForEval)
                    .map(call -> {
                        Map<String, Object> m = new LinkedHashMap<>();
                        m.put("tool", call.tool());
                        m.putAll(call.args());
                        return m;
                    }).toList();
            return new CaseResult(c.slug(), c.lang(), matches(expected, actual), expected, actual, run.error());
        } catch (Exception e) {
            return new CaseResult(c.slug(), c.lang(), false, expected, List.of(), e.getMessage());
        }
    }

    /**
     * Every expected call must be matched by one actual call, and every actual call must be expected,
     * except an extra list_reminders. Only the expected keys are compared; for lastDay, time and
     * toTime a list in the expectation means any of those values.
     */
    static boolean matches(List<Map<String, Object>> expected, List<Map<String, Object>> actual) {
        List<Map<String, Object>> left = new ArrayList<>(actual);
        for (Map<String, Object> e : expected) {
            Optional<Map<String, Object>> hit = left.stream().filter(a -> callMatches(e, a)).findFirst();
            if (hit.isEmpty()) {
                return false;
            }
            left.remove(hit.get());
        }
        boolean listExpected = expected.stream().anyMatch(e -> LIST.equals(e.get("tool")));
        return left.stream().allMatch(a -> LIST.equals(a.get("tool")) && !expected.isEmpty() && !listExpected);
    }

    static boolean callMatches(Map<String, Object> expected, Map<String, Object> actual) {
        for (Map.Entry<String, Object> e : expected.entrySet()) {
            Object want = e.getValue();
            Object got = actual.get(e.getKey());
            String key = e.getKey();
            if (key.equals("days") || key.equals("day")) {
                if (!sameDays(want, got)) {
                    return false;
                }
            } else if (want instanceof Collection<?> anyOf) {
                if (got == null || anyOf.stream().noneMatch(w -> String.valueOf(w).equals(String.valueOf(got)))) {
                    return false;
                }
            } else if (got == null || !String.valueOf(want).equals(String.valueOf(got))) {
                return false;
            }
        }
        return true;
    }

    private static boolean sameDays(Object want, Object got) {
        return new java.util.TreeSet<>(dayList(want)).equals(new java.util.TreeSet<>(dayList(got)));
    }

    private static List<String> dayList(Object o) {
        if (o == null) {
            return List.of();
        }
        if (o instanceof Collection<?> c) {
            return c.stream().map(x -> String.valueOf(x).toUpperCase()).toList();
        }
        return List.of(String.valueOf(o).toUpperCase());
    }

    private List<Slot> schedule(JsonNode node) {
        List<Slot> out = new ArrayList<>();
        if (node == null || !node.isArray()) {
            return out;
        }
        for (JsonNode item : node) {
            LocalTime t = Times.parse(item.path("time").asText()).orElseThrow();
            for (JsonNode d : item.path("days")) {
                for (DayOfWeek day : Times.parseDay(d.asText()).orElseThrow()) {
                    out.add(new Slot(day, t, ScheduleSource.MANUAL, null));
                }
            }
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> parseList(String s) {
        try {
            return json.readValue(s, List.class);
        } catch (Exception e) {
            throw new IllegalStateException("Bad expected json: " + s, e);
        }
    }

    List<Case> cases() {
        return jdbc.query("SELECT slug, lang, message, context::text, expected::text FROM reminder_eval_cases "
                        + "WHERE active ORDER BY id",
                (rs, i) -> new Case(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5)));
    }

    static String report(Summary s) {
        StringBuilder sb = new StringBuilder();
        sb.append("Reminder eval #").append(s.runId()).append(": ").append(s.correct()).append("/").append(s.total())
                .append(" correct (").append(String.format("%.1f", s.accuracy() * 100)).append("%). ")
                .append(s.passed() ? "Passed." : "Below the gate, so it stays admin-only.");
        s.byLang().forEach((k, v) -> sb.append("\n").append(k).append(": ").append((int) v[0]).append("/").append((int) v[1]));
        if (s.gateOpened()) {
            sb.append("\n\nPlain-language reminders are now on for everyone.");
        }
        if (!s.failures().isEmpty()) {
            sb.append("\n\nWrong:");
            for (CaseResult f : s.failures().stream().limit(10).toList()) {
                sb.append("\n• ").append(f.slug()).append("\n  expected ").append(f.expected())
                        .append("\n  got ").append(f.actual());
                if (f.error() != null) {
                    sb.append(" (").append(f.error()).append(")");
                }
            }
        }
        return sb.toString();
    }
}
