package com.apcbadal.interviewer.coach;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/** The Coach's structured output (schema in prompt_versions, name "coach"). */
@JsonIgnoreProperties(ignoreUnknown = true)
public record CoachReport(
        String headline,
        String summary,
        List<String> strengths,
        List<WeakArea> weakAreas,
        List<PlanItem> plan,
        String speechTip,
        String encouragement) {

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record WeakArea(String topic, String why, String evidence, String practice) {
    }

    /** command is a bot command the user can tap, e.g. "/focus kafka"; blank if none fits. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record PlanItem(String focus, String command, String why) {
    }

    private static final Pattern FOCUS = Pattern.compile("^/focus ([a-z0-9][a-z0-9+#.\\-]*)$");

    public CoachReport {
        headline = text(headline);
        summary = text(summary);
        strengths = strengths == null ? List.of() : strengths.stream().limit(3).toList();
        weakAreas = weakAreas == null ? List.of() : weakAreas.stream().limit(3).toList();
        plan = plan == null ? List.of() : plan.stream().limit(4).toList();
        speechTip = text(speechTip);
        encouragement = text(encouragement);
    }

    /**
     * Drops commands that wouldn't work: only /interview, /stats and /focus on a topic the candidate
     * actually practised or has in their stack are kept. The model can't send the user to a dead end.
     */
    public CoachReport withValidCommands(Set<String> knownTopics) {
        List<PlanItem> cleaned = new ArrayList<>();
        for (PlanItem p : plan) {
            String cmd = p.command() == null ? "" : p.command().trim().toLowerCase();
            var m = FOCUS.matcher(cmd);
            boolean ok = cmd.equals("/interview") || cmd.equals("/stats") || (m.matches() && knownTopics.contains(m.group(1)));
            cleaned.add(new PlanItem(p.focus(), ok ? cmd : "", p.why()));
        }
        return new CoachReport(headline, summary, strengths, weakAreas, cleaned, speechTip, encouragement);
    }

    private static final Pattern NUMBER = Pattern.compile("\\d+(?:\\.\\d+)?");
    private static final Pattern SENTENCE = Pattern.compile("(?<=[.!?])\\s+");

    /**
     * The Coach may only repeat numbers it was given. In the free-text fields, a sentence with a number
     * that isn't in the brief (a made-up percentage, a total it worked out) is dropped.
     */
    public CoachReport withKnownNumbers(Set<String> known) {
        return new CoachReport(onlyKnown(headline, known), onlyKnown(summary, known), strengths, weakAreas, plan,
                onlyKnown(speechTip, known), onlyKnown(encouragement, known));
    }

    /** Every number in the brief's JSON, also rounded to whole numbers and one decimal. */
    public static Set<String> numbersIn(String briefJson) {
        Set<String> out = new java.util.HashSet<>(Set.of("10")); // scores are out of 10
        var m = NUMBER.matcher(briefJson == null ? "" : briefJson);
        while (m.find()) {
            String n = m.group();
            out.add(n);
            try {
                double d = Double.parseDouble(n);
                out.add(String.valueOf(Math.round(d)));
                out.add(String.format(java.util.Locale.ROOT, "%.1f", d));
            } catch (NumberFormatException ignored) {
                // not a number after all
            }
        }
        return out;
    }

    static String onlyKnown(String text, Set<String> known) {
        if (text == null || text.isBlank()) {
            return text;
        }
        List<String> kept = new ArrayList<>();
        for (String sentence : SENTENCE.split(text.trim())) {
            var m = NUMBER.matcher(sentence);
            boolean ok = true;
            while (m.find()) {
                if (!known.contains(m.group())) {
                    ok = false;
                    break;
                }
            }
            if (ok) {
                kept.add(sentence);
            }
        }
        return String.join(" ", kept);
    }

    /** The Telegram message. */
    public String toMessage() {
        return toMessage(null);
    }

    /** With the weekly practice insight, built here from SQL numbers rather than by the model. */
    public String toMessage(CoachBrief.Practice practice) {
        StringBuilder sb = new StringBuilder("📈 Your week of practice\n");
        if (!headline.isBlank()) {
            sb.append(headline).append("\n");
        }
        if (practice != null) {
            sb.append("\n").append(practiceBlock(practice));
        }
        if (!summary.isBlank()) {
            sb.append("\n").append(summary).append("\n");
        }
        if (!strengths.isEmpty()) {
            sb.append("\nWorking well\n");
            strengths.forEach(s -> sb.append("• ").append(s).append("\n"));
        }
        if (!weakAreas.isEmpty()) {
            sb.append("\nFocus on\n");
            int n = 1;
            for (WeakArea w : weakAreas) {
                sb.append(n++).append(". ").append(text(w.topic())).append(": ").append(text(w.why())).append("\n");
                if (!text(w.evidence()).isBlank()) {
                    sb.append("   ").append(w.evidence()).append("\n");
                }
                if (!text(w.practice()).isBlank()) {
                    sb.append("   Practice: ").append(w.practice()).append("\n");
                }
            }
        }
        if (!plan.isEmpty()) {
            sb.append("\nNext week\n");
            for (PlanItem p : plan) {
                sb.append("• ").append(text(p.focus()));
                if (p.command() != null && !p.command().isBlank()) {
                    sb.append(" → ").append(p.command());
                }
                sb.append("\n");
            }
        }
        if (!speechTip.isBlank()) {
            sb.append("\n🗣 ").append(speechTip).append("\n");
        }
        if (!encouragement.isBlank()) {
            sb.append("\n").append(encouragement).append("\n");
        }
        sb.append("\nA new report comes every Sunday. /report off stops them.");
        return sb.toString();
    }

    static String practiceBlock(CoachBrief.Practice p) {
        StringBuilder sb = new StringBuilder("🗓 Practice habits\n");
        sb.append("Sessions: ").append(p.sessionsThisWeek()).append(" this week (")
                .append(p.sessionsPreviousWeek()).append(" the week before)\n");
        if (p.streakDays() > 0) {
            sb.append("Streak: ").append(p.streakDays()).append(p.streakDays() == 1 ? " day\n" : " days in a row\n");
        }
        if (p.bestTime() != null) {
            sb.append("Best time: ").append(p.bestTime()).append("\n");
        }
        if (p.weakestTopic() != null) {
            sb.append("Weakest topic: ").append(p.weakestTopic());
            if (p.weakestAverage() != null) {
                sb.append(" (average ").append(p.weakestAverage()).append("/10)");
            }
            sb.append("\n");
        }
        sb.append("Tip: ").append(practiceTip(p)).append("\n");
        return sb.toString();
    }

    /** One suggestion, picked by rules from the numbers. */
    static String practiceTip(CoachBrief.Practice p) {
        boolean manual = "MANUAL".equals(p.reminderMode());
        if ("OFF".equals(p.reminderMode()) || (manual && !p.hasReminders())) {
            return p.bestTime() != null
                    ? "You practise most " + p.bestTime() + ". Send /reminders and I'll nudge you then."
                    : "A reminder helps practice happen. Send /reminders to set one.";
        }
        if (manual && p.bestTime() != null) {
            return "You practise most " + p.bestTime() + ". Smart suggest in /reminders can move your reminders there.";
        }
        if (p.sessionsThisWeek() < p.sessionsPreviousWeek()) {
            return "Fewer sessions than last week. One short /interview today gets you back on track.";
        }
        if (p.weakestTopic() != null) {
            return "Start next week with /focus " + p.weakestTopic() + ".";
        }
        return "Keep it going: a 3-question round takes about 10 minutes.";
    }

    private static String text(String s) {
        return s == null ? "" : s.trim();
    }
}
