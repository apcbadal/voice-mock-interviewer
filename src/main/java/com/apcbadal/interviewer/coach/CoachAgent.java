package com.apcbadal.interviewer.coach;

import java.util.HashSet;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.openai.api.ResponseFormat;
import org.springframework.stereotype.Component;

import com.apcbadal.interviewer.config.InterviewerProperties;
import com.apcbadal.interviewer.domain.Category;
import com.apcbadal.interviewer.prompt.PromptStore;
import com.apcbadal.interviewer.prompt.PromptVersion;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;

/**
 * The Coach: reads one user's week (a {@link CoachBrief}) and writes a short weak-areas report with a
 * plan for the next week. A single structured call; it has no tools and no view of transcripts, the
 * Interviewer's choices or the Grader's reasoning, only the outcomes in the brief.
 */
@Component
public class CoachAgent {

    public static final String PROMPT = "coach";
    private static final Logger log = LoggerFactory.getLogger(CoachAgent.class);

    /** The report plus what produced it. */
    public record Written(CoachReport report, int promptVersion, String model) {
    }

    private final ChatClient chat;
    private final PromptStore prompts;
    private final InterviewerProperties.Coach props;
    private final ObjectMapper json = new ObjectMapper()
            .registerModule(new JavaTimeModule())
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    public CoachAgent(ChatClient chat, PromptStore prompts, InterviewerProperties props) {
        this.chat = chat;
        this.prompts = prompts;
        this.props = props.coach();
    }

    public Written write(CoachBrief brief) {
        PromptVersion p = prompts.active(PROMPT);
        String user = "<brief>\n" + toJson(brief) + "\n</brief>";
        String content;
        try {
            content = call(p, user, true);
        } catch (RuntimeException e) {
            String m = e.getMessage() == null ? "" : e.getMessage();
            if (!m.startsWith("400") && !m.contains("json_validate_failed")) {
                throw e;
            }
            log.warn("Coach strict schema rejected ({}), retrying without a response format", m.lines().findFirst().orElse(""));
            content = call(p, user, false);
        }
        CoachReport report = parse(content).withValidCommands(knownTopics(brief))
                .withKnownNumbers(CoachReport.numbersIn(toJson(brief)));
        return new Written(report, p.version(), props.model());
    }

    private String call(PromptVersion p, String user, boolean strict) {
        OpenAiChatOptions.Builder options = OpenAiChatOptions.builder().model(props.model()).temperature(props.temperature());
        String system = p.systemPrompt();
        if (strict) {
            options.responseFormat(ResponseFormat.builder()
                    .type(ResponseFormat.Type.JSON_SCHEMA)
                    .jsonSchema(ResponseFormat.JsonSchema.builder().name("coach_report").schema(p.schemaJson()).strict(true).build())
                    .build());
        } else {
            system += "\n\n<schema>\nReturn one JSON object matching this JSON Schema, with no other text:\n"
                    + p.schemaJson() + "\n</schema>";
        }
        return chat.prompt().system(system).user(user).options(options.build()).call().content();
    }

    CoachReport parse(String content) {
        if (content == null) {
            throw new IllegalStateException("Coach returned nothing");
        }
        int start = content.indexOf('{');
        int end = content.lastIndexOf('}');
        if (start < 0 || end <= start) {
            throw new IllegalStateException("Coach response has no JSON object");
        }
        try {
            return json.readValue(content.substring(start, end + 1), CoachReport.class);
        } catch (Exception e) {
            throw new IllegalStateException("Coach returned invalid JSON: " + e.getMessage(), e);
        }
    }

    /** Topics a /focus command may point at: practised this week, in the stack, or a category. */
    static Set<String> knownTopics(CoachBrief brief) {
        Set<String> topics = new HashSet<>(brief.stackTopics() == null ? Set.of() : brief.stackTopics());
        if (brief.topics() != null) {
            brief.topics().forEach(t -> topics.add(t.topic()));
        }
        for (Category c : Category.values()) {
            topics.add(c.slug());
        }
        return topics;
    }

    String toJson(Object o) {
        try {
            return json.writeValueAsString(o);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
