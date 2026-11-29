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

    /** The Telegram message. */
    public String toMessage() {
        StringBuilder sb = new StringBuilder("📈 Your week of practice\n");
        if (!headline.isBlank()) {
            sb.append(headline).append("\n");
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
        sb.append("\nA new report comes every Sunday evening. /report off stops them.");
        return sb.toString();
    }

    private static String text(String s) {
        return s == null ? "" : s.trim();
    }
}
