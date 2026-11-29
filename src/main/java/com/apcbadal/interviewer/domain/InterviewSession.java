package com.apcbadal.interviewer.domain;

import java.time.Instant;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;

@Entity
@Table(name = "interview_sessions")
public class InterviewSession {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "chat_id", nullable = false)
    private Long chatId;

    /** Topic the user asked for (/focus kafka), or null. */
    private String topic;

    /** Category the user asked for (/focus system-design), or null. */
    @Column(name = "focus_category")
    private String focusCategory;

    @Enumerated(EnumType.STRING)
    private SessionState state;

    @ManyToOne(fetch = FetchType.EAGER)
    @JoinColumn(name = "current_question_id")
    private Question currentQuestion;

    /** Set while the pending prompt is a follow-up rather than the main question. */
    @Column(name = "follow_up_text")
    private String followUpText;

    @Column(name = "follow_ups_asked")
    private int followUpsAsked;

    @Column(name = "questions_asked")
    private int questionsAsked;

    /** How many questions the user chose for this interview (1-50). */
    @Column(name = "total_questions")
    private int totalQuestions = 5;

    /** Current difficulty rung, adapted after each answer. */
    private String difficulty;

    @Column(name = "started_at")
    private Instant startedAt = Instant.now();

    @Column(name = "ended_at")
    private Instant endedAt;

    protected InterviewSession() {
    }

    public InterviewSession(Long chatId, String topic, Category focusCategory, int totalQuestions, String difficulty) {
        this.chatId = chatId;
        this.topic = topic;
        this.focusCategory = focusCategory == null ? null : focusCategory.slug();
        this.totalQuestions = totalQuestions;
        this.difficulty = difficulty;
        this.state = SessionState.AWAITING_ANSWER;
    }

    public boolean isMixed() {
        return topic == null && focusCategory == null;
    }

    public String focusLabel() {
        if (topic != null) {
            return topic;
        }
        return focusCategory == null ? "mixed" : Category.fromSlug(focusCategory).map(Category::label).orElse(focusCategory);
    }

    /** The text the user is currently answering. */
    public String pendingPrompt() {
        return followUpText != null ? followUpText : currentQuestion.getText();
    }

    public void askQuestion(Question q) {
        this.currentQuestion = q;
        this.followUpText = null;
        this.followUpsAsked = 0;
        this.questionsAsked++;
        this.state = SessionState.AWAITING_ANSWER;
    }

    public void askFollowUp(String followUp) {
        this.followUpText = followUp;
        this.followUpsAsked++;
        this.state = SessionState.AWAITING_ANSWER;
    }

    public void finish() {
        this.state = SessionState.FINISHED;
        this.endedAt = Instant.now();
    }

    public Long getId() { return id; }
    public Long getChatId() { return chatId; }
    public String getTopic() { return topic; }
    public String getFocusCategory() { return focusCategory; }
    public SessionState getState() { return state; }
    public void setState(SessionState state) { this.state = state; }
    public Question getCurrentQuestion() { return currentQuestion; }
    public String getFollowUpText() { return followUpText; }
    public int getFollowUpsAsked() { return followUpsAsked; }
    public int getQuestionsAsked() { return questionsAsked; }
    public int getTotalQuestions() { return totalQuestions; }
    public String getDifficulty() { return difficulty; }
    public void setDifficulty(String difficulty) { this.difficulty = difficulty; }
    public Instant getStartedAt() { return startedAt; }
    public Instant getEndedAt() { return endedAt; }
}
