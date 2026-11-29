package com.apcbadal.interviewer.domain;

import java.util.Arrays;
import java.util.Locale;
import java.util.Optional;

/**
 * Question categories. "Stack-based" categories take their topic from the user's stack
 * (React, Java, AWS…); the others use the category itself as the topic.
 */
public enum Category {
    TECH_STACK("tech-stack", "Tech stack / frameworks", true),
    LANGUAGE("language", "Coding language", true),
    DATABASE("database", "Databases", true),
    CLOUD_DEVOPS("cloud-devops", "Cloud & DevOps", true),
    ARCHITECTURE("architecture", "Architecture", false),
    ALGORITHMS("algorithms", "Algorithms & data structures", false),
    SYSTEM_DESIGN("system-design", "System design (HLD)", false),
    LLD("design", "Low-level design & patterns", false),
    PRODUCT("product", "Product management", false),
    BEHAVIORAL("behavioral", "Behavioural", false);

    private final String slug;
    private final String label;
    private final boolean stackBased;

    Category(String slug, String label, boolean stackBased) {
        this.slug = slug;
        this.label = label;
        this.stackBased = stackBased;
    }

    public String slug() { return slug; }
    public String label() { return label; }
    public boolean stackBased() { return stackBased; }

    public static Optional<Category> fromSlug(String value) {
        if (value == null) {
            return Optional.empty();
        }
        String v = value.trim().toLowerCase(Locale.ROOT).replace('_', '-').replace(' ', '-');
        return Arrays.stream(values())
                .filter(c -> c.slug.equals(v) || c.name().equalsIgnoreCase(value.trim())
                        || (v.equals("hld") && c == SYSTEM_DESIGN)
                        || (v.equals("lld") && c == LLD)
                        || (v.equals("dsa") && c == ALGORITHMS)
                        || (v.equals("pm") && c == PRODUCT)
                        || (v.equals("behavioural") && c == BEHAVIORAL))
                .findFirst();
    }
}
