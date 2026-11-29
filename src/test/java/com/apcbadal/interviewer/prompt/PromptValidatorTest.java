package com.apcbadal.interviewer.prompt;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.ObjectMapper;

class PromptValidatorTest {

    private static final String SYSTEM = com.apcbadal.interviewer.grading.GraderPromptsTest.SYSTEM;
    private static final String SCHEMA = com.apcbadal.interviewer.grading.GraderPromptsTest.SCHEMA;
    private static final String EXAMPLES = com.apcbadal.interviewer.grading.GraderPromptsTest.EXAMPLES;

    private final PromptValidator validator = new PromptValidator(new ObjectMapper());

    @Test
    void acceptsAValidPrompt() {
        List<String> problems = validator.validateGrader(SYSTEM, EXAMPLES, SCHEMA);
        assertTrue(problems.isEmpty(), problems.toString());
    }

    @Test
    void rejectsAMissingPlaceholder() {
        assertHas(validator.validateGrader(SYSTEM.replace("{{level}}", ""), EXAMPLES, SCHEMA), "{{level}}");
    }

    @Test
    void rejectsASchemaThatIsNotStrict() {
        String loose = SCHEMA.replace("\"additionalProperties\":false", "\"additionalProperties\":true");
        assertHas(validator.validateGrader(SYSTEM, EXAMPLES, loose), "additionalProperties");
        String partial = SCHEMA.replace(",\"followUpQuestion\"]", "]");
        assertHas(validator.validateGrader(SYSTEM, EXAMPLES, partial), "required");
    }

    @Test
    void rejectsExamplesThatDontMatchTheSchema() {
        assertHas(validator.validateGrader(SYSTEM, EXAMPLES.replace("\"overall\":6", "\"overall\":11"), SCHEMA),
                "overall must be a whole number");
        assertHas(validator.validateGrader(SYSTEM, EXAMPLES.replace(",\"followUpQuestion\":\"\"", ""), SCHEMA),
                "match the schema");
        assertHas(validator.validateGrader(SYSTEM, "[]", SCHEMA), "non-empty");
        assertHas(validator.validateGrader(SYSTEM, "not json", SCHEMA), "not valid JSON");
    }

    private static void assertHas(List<String> problems, String fragment) {
        assertTrue(problems.stream().anyMatch(p -> p.contains(fragment)),
                "expected a problem containing '" + fragment + "' but got " + problems);
    }
}
