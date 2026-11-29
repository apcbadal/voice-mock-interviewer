package com.apcbadal.interviewer.domain;

import java.time.Instant;
import java.util.List;

import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/** One graded answer: to a main question or to a follow-up. */
@Entity
@Table(name = "attempts")
public class Attempt {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "session_id", nullable = false)
    private Long sessionId;

    @Column(name = "chat_id", nullable = false)
    private Long chatId;

    @Column(name = "question_id", nullable = false)
    private Long questionId;

    private String topic;

    private String category;

    @Column(name = "is_follow_up")
    private boolean followUp;

    @Column(name = "prompt_text")
    private String promptText;

    private String transcript;

    /** Rubric v2 scores (1-10). */
    private Integer correctness;
    private Integer depth;
    private int clarity;
    private int overall;

    /** Rubric v1 scores; null for attempts graded with v2. */
    private Integer coverage;
    private Integer structure;

    /** Grader prompt version that scored this attempt; null for the old built-in prompt. */
    @Column(name = "prompt_version")
    private Integer promptVersion;

    @Column(name = "filler_count")
    private int fillerCount;

    @Column(name = "words_per_minute")
    private Integer wordsPerMinute;

    @Column(name = "duration_sec")
    private Integer durationSec;

    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(name = "missed_points", columnDefinition = "text[]")
    private List<String> missedPoints;

    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(name = "covered_points", columnDefinition = "text[]")
    private List<String> coveredPoints;

    private String feedback;

    @Column(name = "created_at")
    private Instant createdAt = Instant.now();

    protected Attempt() {
    }

    public Attempt(InterviewSession session, String transcript, Integer durationSec) {
        this.sessionId = session.getId();
        this.chatId = session.getChatId();
        this.questionId = session.getCurrentQuestion().getId();
        this.topic = session.getCurrentQuestion().getTopic();
        this.category = session.getCurrentQuestion().getCategory();
        this.followUp = session.getFollowUpText() != null;
        this.promptText = session.pendingPrompt();
        this.transcript = transcript;
        this.durationSec = durationSec;
    }

    public void applyGrade(com.apcbadal.interviewer.grading.Grade grade, int promptVersion) {
        this.correctness = grade.correctness();
        this.depth = grade.depth();
        this.clarity = grade.clarity();
        this.overall = grade.overall();
        this.coveredPoints = grade.coveredPoints();
        this.missedPoints = grade.missedPoints();
        this.feedback = grade.feedback();
        this.promptVersion = promptVersion;
    }

    public void applySpeechMetrics(int fillerCount, Integer wordsPerMinute) {
        this.fillerCount = fillerCount;
        this.wordsPerMinute = wordsPerMinute;
    }

    public Long getId() { return id; }
    public Long getSessionId() { return sessionId; }
    public Long getQuestionId() { return questionId; }
    public String getTopic() { return topic; }
    public String getCategory() { return category; }
    public boolean isFollowUp() { return followUp; }
    public String getTranscript() { return transcript; }
    public Integer getCorrectness() { return correctness; }
    public Integer getDepth() { return depth; }
    public int getClarity() { return clarity; }
    public Integer getCoverage() { return coverage; }
    public Integer getStructure() { return structure; }
    public Integer getPromptVersion() { return promptVersion; }
    public String getPromptText() { return promptText; }
    public Long getChatId() { return chatId; }
    public List<String> getCoveredPoints() { return coveredPoints; }
    public int getOverall() { return overall; }
    public int getFillerCount() { return fillerCount; }
    public Integer getWordsPerMinute() { return wordsPerMinute; }
    public List<String> getMissedPoints() { return missedPoints; }
    public String getFeedback() { return feedback; }
}
