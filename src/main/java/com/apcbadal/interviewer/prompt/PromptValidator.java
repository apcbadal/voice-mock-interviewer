package com.apcbadal.interviewer.prompt;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import com.apcbadal.interviewer.grading.GradingRequest;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Checks a grader prompt before it is saved: placeholders present, schema usable in strict mode,
 * and every few-shot example shaped like a real request and a real response.
 */
public final class PromptValidator {

    static final List<String> PLACEHOLDERS = List.of("{{examples}}", "{{category_rubric}}", "{{level}}");
    /** Fields the Grade record reads; the schema must define all of them. */
    static final List<String> GRADE_FIELDS = List.of("correctness", "depth", "clarity", "overall",
            "coveredPoints", "missedPoints", "feedback", "modelAnswer", "followUpQuestion");
    static final List<String> SCORE_FIELDS = List.of("correctness", "depth", "clarity", "overall");
    private static final int MAX_SYSTEM_CHARS = 20_000;

    private final ObjectMapper json;

    public PromptValidator(ObjectMapper json) {
        this.json = json;
    }

    /** Returns the problems found; empty means the prompt can be saved. */
    public List<String> validateGrader(String systemPrompt, String examplesJson, String schemaJson) {
        List<String> problems = new ArrayList<>();

        if (systemPrompt == null || systemPrompt.isBlank()) {
            problems.add("system is empty");
        } else {
            for (String p : PLACEHOLDERS) {
                if (!systemPrompt.contains(p)) {
                    problems.add("system is missing the placeholder " + p);
                }
            }
            if (systemPrompt.length() > MAX_SYSTEM_CHARS) {
                problems.add("system is longer than " + MAX_SYSTEM_CHARS + " characters");
            }
        }

        Set<String> schemaProps = new HashSet<>();
        try {
            JsonNode schema = json.readTree(schemaJson);
            if (schema == null || !schema.isObject() || !"object".equals(schema.path("type").asText())) {
                problems.add("schema must be a JSON object with \"type\": \"object\"");
            } else {
                schema.path("properties").fieldNames().forEachRemaining(schemaProps::add);
                Set<String> required = new HashSet<>();
                schema.path("required").forEach(n -> required.add(n.asText()));
                if (!required.equals(schemaProps)) {
                    problems.add("schema: strict mode needs every property in \"required\"");
                }
                if (!schema.path("additionalProperties").isBoolean() || schema.path("additionalProperties").asBoolean()) {
                    problems.add("schema: set \"additionalProperties\": false");
                }
                for (String f : GRADE_FIELDS) {
                    if (!schemaProps.contains(f)) {
                        problems.add("schema is missing the property " + f);
                    }
                }
            }
        } catch (Exception e) {
            problems.add("schema is not valid JSON: " + e.getMessage());
        }

        try {
            JsonNode examples = json.readTree(examplesJson);
            if (examples == null || !examples.isArray() || examples.isEmpty()) {
                problems.add("examples must be a non-empty JSON array");
            } else {
                for (int i = 0; i < examples.size(); i++) {
                    checkExample(i + 1, examples.get(i), schemaProps, problems);
                }
            }
        } catch (Exception e) {
            problems.add("examples are not valid JSON: " + e.getMessage());
        }
        return problems;
    }

    private void checkExample(int n, JsonNode example, Set<String> schemaProps, List<String> problems) {
        try {
            GradingRequest input = json.treeToValue(example.path("input"), GradingRequest.class);
            if (input == null || input.question() == null || input.question().isBlank() || input.transcript().isBlank()) {
                problems.add("example " + n + ": input needs at least question and transcript");
            }
        } catch (Exception e) {
            problems.add("example " + n + ": input is not a valid grading request: " + e.getMessage());
        }
        JsonNode output = example.path("output");
        if (!output.isObject()) {
            problems.add("example " + n + ": output must be a JSON object");
            return;
        }
        Set<String> keys = new HashSet<>();
        output.fieldNames().forEachRemaining(keys::add);
        if (!schemaProps.isEmpty() && !keys.equals(schemaProps)) {
            problems.add("example " + n + ": output fields must match the schema properties exactly");
        }
        for (String f : SCORE_FIELDS) {
            JsonNode v = output.path(f);
            if (!v.isInt() || v.asInt() < 1 || v.asInt() > 10) {
                problems.add("example " + n + ": " + f + " must be a whole number from 1 to 10");
            }
        }
    }
}
