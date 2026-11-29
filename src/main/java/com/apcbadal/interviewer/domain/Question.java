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

@Entity
@Table(name = "questions")
public class Question {

    /** Seed questions have fixed ids; generated ones come from questions_id_seq (10000+). */
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** Topic slug, e.g. react, java, system-design. */
    private String topic;

    /** Category slug, see {@link Category}. */
    private String category;

    /** easy | medium | hard */
    private String difficulty;

    @Column(name = "question_text")
    private String text;

    /** What a strong answer should cover; fed to the grader as the rubric. */
    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(name = "key_points", columnDefinition = "text[]")
    private List<String> keyPoints;

    /** seed | generated */
    private String source;

    @Column(name = "flagged_count")
    private int flaggedCount;

    @Column(name = "created_by")
    private Long createdBy;

    @Column(name = "created_at")
    private Instant createdAt = Instant.now();

    /** Cached "ideal answer", generated the first time someone asks for it. */
    @Column(name = "model_answer")
    private String modelAnswer;

    protected Question() {
    }

    public static Question generated(String topic, Category category, String difficulty, String text,
                                     List<String> keyPoints, Long createdBy) {
        Question q = new Question();
        q.topic = topic;
        q.category = category.slug();
        q.difficulty = difficulty;
        q.text = text;
        q.keyPoints = keyPoints;
        q.source = "generated";
        q.createdBy = createdBy;
        return q;
    }

    public Category categoryEnum() {
        return Category.fromSlug(category).orElse(Category.TECH_STACK);
    }

    public void flag() {
        flaggedCount++;
    }

    public Long getId() { return id; }
    public String getTopic() { return topic; }
    public String getCategory() { return category; }
    public String getDifficulty() { return difficulty; }
    public String getText() { return text; }
    public List<String> getKeyPoints() { return keyPoints; }
    public String getSource() { return source; }
    public int getFlaggedCount() { return flaggedCount; }
    public String getModelAnswer() { return modelAnswer; }
    public void setModelAnswer(String modelAnswer) { this.modelAnswer = modelAnswer; }
}
