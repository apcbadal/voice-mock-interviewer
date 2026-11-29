package com.apcbadal.interviewer.domain;

import java.time.Instant;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/** One technology in a user's stack, with a tier: 1 primary, 2 secondary, 3 tertiary, 4+ other. */
@Entity
@Table(name = "user_stack")
public class StackItem {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "chat_id", nullable = false)
    private Long chatId;

    private String topic;

    @Column(name = "display_name")
    private String displayName;

    private String category;

    private int tier;

    @Column(name = "created_at")
    private Instant createdAt = Instant.now();

    protected StackItem() {
    }

    public StackItem(Long chatId, String topic, String displayName, Category category, int tier) {
        this.chatId = chatId;
        this.topic = topic;
        this.displayName = displayName;
        this.category = category.slug();
        this.tier = tier;
    }

    public static String tierLabel(int tier) {
        return switch (tier) {
            case 1 -> "primary";
            case 2 -> "secondary";
            case 3 -> "tertiary";
            default -> "other";
        };
    }

    public Long getId() { return id; }
    public Long getChatId() { return chatId; }
    public String getTopic() { return topic; }
    public String getDisplayName() { return displayName; }
    public String getCategory() { return category; }
    public int getTier() { return tier; }
    public void setTier(int tier) { this.tier = tier; }
}
