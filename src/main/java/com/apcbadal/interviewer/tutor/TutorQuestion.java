package com.apcbadal.interviewer.tutor;

import java.time.Instant;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/** A question a user asked the bot, with the answer it gave. */
@Entity
@Table(name = "tutor_questions")
public class TutorQuestion {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "chat_id", nullable = false)
    private Long chatId;

    private String level;

    private String question;

    private String answer;

    @Column(name = "created_at")
    private Instant createdAt = Instant.now();

    protected TutorQuestion() {
    }

    public TutorQuestion(Long chatId, String level, String question, String answer) {
        this.chatId = chatId;
        this.level = level;
        this.question = question;
        this.answer = answer;
    }

    public Long getId() { return id; }
    public String getAnswer() { return answer; }
}
