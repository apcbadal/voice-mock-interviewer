package com.apcbadal.interviewer.domain;

import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;

@Entity
@Table(name = "user_profiles")
public class UserProfile {

    @Id
    @Column(name = "chat_id")
    private Long chatId;

    /** Public, stable id for the user (independent of their Telegram id). */
    @Column(name = "user_id", nullable = false, unique = true, updatable = false)
    private UUID userId = UUID.randomUUID();

    @Column(name = "display_name")
    private String displayName;

    /** False once the user blocks the bot; such profiles are deleted after 90 days. */
    private boolean active = true;

    @Column(name = "inactive_since")
    private Instant inactiveSince;

    /** Last question count the user picked; pre-selected next time. */
    @Column(name = "default_question_count")
    private int defaultQuestionCount = 5;

    /** Focus typed with /interview, kept while the user picks a question count. */
    @Column(name = "pending_focus")
    private String pendingFocus;

    /** Role enum name; null until chosen. */
    private String role;

    /** 0-2 | 3-5 | 5-8 | 8+ */
    private String level;

    /** Index of the current onboarding step; null once onboarding is complete. */
    @Column(name = "onboarding_step")
    private Integer onboardingStep;

    /** Set when we are waiting for a typed value (an "Other…" answer). */
    @Column(name = "awaiting_input")
    private String awaitingInput;

    @Column(name = "created_at")
    private Instant createdAt = Instant.now();

    @Column(name = "updated_at")
    private Instant updatedAt = Instant.now();

    protected UserProfile() {
    }

    public UserProfile(Long chatId, String displayName) {
        this.chatId = chatId;
        this.displayName = displayName;
        this.onboardingStep = -1; // -1 = role not picked yet
    }

    @PreUpdate
    void touch() {
        updatedAt = Instant.now();
    }

    public boolean isOnboarded() {
        return onboardingStep == null && role != null;
    }

    public Role roleEnum() {
        return role == null ? Role.FULL_STACK : Role.valueOf(role);
    }

    public void markInactive() {
        if (active) {
            active = false;
            inactiveSince = Instant.now();
        }
    }

    public void markActive() {
        active = true;
        inactiveSince = null;
    }

    public int getDefaultQuestionCount() { return defaultQuestionCount; }
    public void setDefaultQuestionCount(int n) { this.defaultQuestionCount = n; }
    public String getPendingFocus() { return pendingFocus; }
    public void setPendingFocus(String pendingFocus) { this.pendingFocus = pendingFocus; }

    public Long getChatId() { return chatId; }
    public UUID getUserId() { return userId; }
    public boolean isActive() { return active; }
    public String getDisplayName() { return displayName; }
    public void setDisplayName(String displayName) { this.displayName = displayName; }
    public String getRole() { return role; }
    public void setRole(Role role) { this.role = role == null ? null : role.name(); }
    public String getLevel() { return level; }
    public void setLevel(String level) { this.level = level; }
    public Integer getOnboardingStep() { return onboardingStep; }
    public void setOnboardingStep(Integer onboardingStep) { this.onboardingStep = onboardingStep; }
    public String getAwaitingInput() { return awaitingInput; }
    public void setAwaitingInput(String awaitingInput) { this.awaitingInput = awaitingInput; }
}
