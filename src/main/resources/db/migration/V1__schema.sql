CREATE TABLE questions (
    id            BIGINT PRIMARY KEY,
    topic         TEXT   NOT NULL,
    difficulty    TEXT   NOT NULL CHECK (difficulty IN ('easy', 'medium', 'hard')),
    question_text TEXT   NOT NULL,
    key_points    TEXT[] NOT NULL
);

CREATE INDEX idx_questions_topic ON questions (topic);

CREATE TABLE interview_sessions (
    id                  BIGSERIAL PRIMARY KEY,
    chat_id             BIGINT      NOT NULL,
    topic               TEXT,
    state               TEXT        NOT NULL,
    current_question_id BIGINT REFERENCES questions (id),
    follow_up_text      TEXT,
    follow_ups_asked    INT         NOT NULL DEFAULT 0,
    questions_asked     INT         NOT NULL DEFAULT 0,
    started_at          TIMESTAMPTZ NOT NULL DEFAULT now(),
    ended_at            TIMESTAMPTZ
);

CREATE INDEX idx_sessions_chat_state ON interview_sessions (chat_id, state);

CREATE TABLE attempts (
    id               BIGSERIAL PRIMARY KEY,
    session_id       BIGINT      NOT NULL REFERENCES interview_sessions (id),
    chat_id          BIGINT      NOT NULL,
    question_id      BIGINT      NOT NULL REFERENCES questions (id),
    topic            TEXT        NOT NULL,
    is_follow_up     BOOLEAN     NOT NULL DEFAULT FALSE,
    prompt_text      TEXT        NOT NULL,
    transcript       TEXT        NOT NULL,
    coverage         INT         NOT NULL,
    clarity          INT         NOT NULL,
    structure        INT         NOT NULL,
    overall          INT         NOT NULL,
    filler_count     INT         NOT NULL DEFAULT 0,
    words_per_minute INT,
    duration_sec     INT,
    missed_points    TEXT[],
    feedback         TEXT,
    created_at       TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX idx_attempts_chat_topic ON attempts (chat_id, topic);
CREATE INDEX idx_attempts_session ON attempts (session_id);
