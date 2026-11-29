-- AI tutor: questions users ask the bot, and a cached "ideal answer" per interview question.

CREATE TABLE tutor_questions (
    id         BIGSERIAL PRIMARY KEY,
    chat_id    BIGINT      NOT NULL,
    level      TEXT,
    question   TEXT        NOT NULL,
    answer     TEXT        NOT NULL,
    embedding  vector(768),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX idx_tutor_chat_created ON tutor_questions (chat_id, created_at);
CREATE INDEX idx_tutor_embedding ON tutor_questions USING hnsw (embedding vector_cosine_ops);

-- Generated once per interview question, then shown to every user who taps "💡 Ideal answer".
ALTER TABLE questions ADD COLUMN model_answer TEXT;
