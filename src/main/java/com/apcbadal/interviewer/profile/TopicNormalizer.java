package com.apcbadal.interviewer.profile;

import java.util.Arrays;
import java.util.Optional;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.stereotype.Component;

import com.apcbadal.interviewer.domain.Category;

/**
 * Turns whatever the user typed ("svelte kit", "Apache Flink", "LLD") into a topic slug + category.
 * Known names are matched locally; unknown ones go to the LLM once.
 */
@Component
public class TopicNormalizer {

    private static final Logger log = LoggerFactory.getLogger(TopicNormalizer.class);

    public record Topic(String slug, String label, Category category) {
    }

    record LlmTopic(String name, String category, boolean valid) {
    }

    private final ChatClient chat;

    public TopicNormalizer(ChatClient chat) {
        this.chat = chat;
    }

    /** @param expected category the user is answering for (e.g. the "Frontend?" step), or null */
    public Optional<Topic> normalize(String userText, Category expected) {
        if (userText == null || userText.isBlank() || userText.length() > 60) {
            return Optional.empty();
        }
        var known = StackCatalog.match(userText);
        if (known.isPresent()) {
            var t = known.get();
            return Optional.of(new Topic(t.slug(), t.label(), t.category()));
        }
        var category = Category.fromSlug(userText);
        if (category.isPresent() && !category.get().stackBased()) {
            return Optional.of(new Topic(category.get().slug(), category.get().label(), category.get()));
        }
        return askLlm(userText, expected);
    }

    private Optional<Topic> askLlm(String userText, Category expected) {
        String categories = Arrays.stream(Category.values())
                .map(c -> c.slug() + " (" + c.label() + ")")
                .collect(Collectors.joining(", "));
        try {
            LlmTopic t = chat.prompt()
                    .system("""
                            You map a technology or interview topic typed by a user to a canonical name and category.
                            Categories: %s.
                            name: the official short name, correctly capitalised (e.g. "SvelteKit", "Apache Flink").
                            category: one category slug from the list.
                            valid: false if the text is not a real technology, skill or interview topic.
                            """.formatted(categories))
                    .user("Text: " + userText + (expected != null ? "\nLikely category: " + expected.slug() : ""))
                    .call()
                    .entity(LlmTopic.class);
            if (t == null || !t.valid() || t.name() == null || t.name().isBlank()) {
                return Optional.empty();
            }
            Category c = Category.fromSlug(t.category()).orElse(expected != null ? expected : Category.TECH_STACK);
            String slug = StackCatalog.match(t.name()).map(StackCatalog.Tech::slug)
                    .orElse(StackCatalog.slugify(t.name()));
            return Optional.of(new Topic(slug, t.name().trim(), c));
        } catch (Exception e) {
            log.warn("Topic normalisation failed for '{}': {}", userText, e.getMessage());
            // Fall back to a plain slug so the user is never blocked by an LLM hiccup.
            return Optional.of(new Topic(StackCatalog.slugify(userText), userText.trim(),
                    expected != null ? expected : Category.TECH_STACK));
        }
    }
}
