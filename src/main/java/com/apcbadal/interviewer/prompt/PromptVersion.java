package com.apcbadal.interviewer.prompt;

import java.time.Instant;

/**
 * One version of a prompt, stored in prompt_versions.
 *
 * @param examplesJson few-shot examples as a JSON array of {"input": GradingRequest, "output": Grade}
 * @param schemaJson   JSON schema the response must match
 * @param status       candidate (not live yet), active (live), or retired
 */
public record PromptVersion(
        long id,
        String name,
        int version,
        String status,
        String systemPrompt,
        String examplesJson,
        String schemaJson,
        String notes,
        Instant createdAt,
        Instant activatedAt) {

    public static final String GRADER = "grader";

    public boolean isActive() {
        return "active".equals(status);
    }

    public String label() {
        return "v" + version;
    }
}
