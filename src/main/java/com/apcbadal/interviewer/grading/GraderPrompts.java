package com.apcbadal.interviewer.grading;

import java.util.stream.Collectors;

import com.apcbadal.interviewer.domain.Category;
import com.apcbadal.interviewer.prompt.PromptVersion;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Renders one grader prompt version (from prompt_versions) into the system and user messages.
 * Few-shot example inputs are rendered with the same code as real requests, so examples and live
 * calls always look alike to the model.
 */
public final class GraderPrompts {

    private final int version;
    private final String systemTemplate;
    private final String renderedExamples;
    private final String schema;

    public GraderPrompts(int version, String systemTemplate, String examplesJson, String schemaJson, ObjectMapper json) {
        this.version = version;
        this.systemTemplate = systemTemplate;
        this.schema = schemaJson;
        this.renderedExamples = renderExamples(examplesJson, json);
    }

    public static GraderPrompts from(PromptVersion v, ObjectMapper json) {
        return new GraderPrompts(v.version(), v.systemPrompt(), v.examplesJson(), v.schemaJson(), json);
    }

    public int version() {
        return version;
    }

    public String schema() {
        return schema;
    }

    public String system(GradingRequest r) {
        return systemTemplate
                .replace("{{category_rubric}}", categoryRubric(r.category()))
                .replace("{{level}}", r.level())
                .replace("{{examples}}", renderedExamples);
    }

    public String user(GradingRequest r) {
        StringBuilder sb = new StringBuilder();
        sb.append("<context><role>").append(esc(r.role())).append("</role>")
                .append("<level>").append(esc(r.level())).append("</level>")
                .append("<topic>").append(esc(r.topic())).append("</topic>")
                .append("<category>").append(esc(r.category().label())).append("</category>")
                .append("<difficulty>").append(esc(r.difficulty())).append("</difficulty></context>\n");
        sb.append("<question>").append(esc(r.question())).append("</question>\n");
        sb.append("<key_points>\n")
                .append(r.keyPoints().stream().map(p -> "- " + esc(p)).collect(Collectors.joining("\n")))
                .append("\n</key_points>\n");
        if (r.isFollowUp()) {
            sb.append("<follow_up>").append(esc(r.followUpQuestion())).append("</follow_up>\n");
        }
        if (r.hasReferenceAnswer()) {
            sb.append("<reference_answer>").append(esc(r.referenceAnswer())).append("</reference_answer>\n");
        }
        sb.append("<transcript>").append(esc(r.transcript())).append("</transcript>");
        return sb.toString();
    }

    private String renderExamples(String examplesJson, ObjectMapper json) {
        try {
            StringBuilder sb = new StringBuilder();
            for (JsonNode ex : json.readTree(examplesJson)) {
                GradingRequest input = json.treeToValue(ex.path("input"), GradingRequest.class);
                sb.append("<example>\n<input>\n").append(user(input)).append("\n</input>\n<output>")
                        .append(ex.path("output").toString()).append("</output>\n</example>\n\n");
            }
            return sb.toString().strip();
        } catch (Exception e) {
            throw new IllegalStateException("Grader prompt v" + version + " has invalid examples JSON", e);
        }
    }

    /** What a good answer looks like for each kind of question. */
    static String categoryRubric(Category category) {
        return switch (category) {
            case ALGORITHMS -> "Approach and why it works; correct time and space complexity; edge cases; "
                    + "a brute-force baseline before optimising. Code is not expected in a spoken answer.";
            case SYSTEM_DESIGN -> "Clarifies requirements and scale; core components and data flow; "
                    + "data model and storage choice; scaling, caching, failure handling; explicit trade-offs.";
            case LLD -> "Clear responsibilities and entities; sensible interfaces; fitting patterns and SOLID; "
                    + "extensibility and testability.";
            case ARCHITECTURE -> "Correct concepts; when to use it and when not to; trade-offs and failure modes; "
                    + "a concrete example from real systems.";
            case PRODUCT -> "Frames the user and the problem first; structured thinking; clear success metrics; "
                    + "prioritisation with trade-offs; a concrete recommendation.";
            case BEHAVIORAL -> "STAR structure (situation, task, action, result); the candidate's own actions "
                    + "(\"I\", not only \"we\"); a measurable result; reflection or learning.";
            default -> "Technical accuracy; how it works under the hood; when to use what; practical "
                    + "experience, pitfalls or a real-world example.";
        };
    }

    /** Keeps user text from closing our XML tags. */
    private static String esc(String s) {
        return s == null ? "" : s.replace("<", "‹").replace(">", "›");
    }
}
