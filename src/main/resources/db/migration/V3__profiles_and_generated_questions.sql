-- Profiles, tech stacks, categories and LLM-generated questions.

CREATE EXTENSION IF NOT EXISTS pg_trgm;   -- similarity() used to reject near-duplicate questions

-- ---------------------------------------------------------------- questions
ALTER TABLE questions ADD COLUMN category      TEXT;
ALTER TABLE questions ADD COLUMN source        TEXT        NOT NULL DEFAULT 'seed';   -- seed | generated
ALTER TABLE questions ADD COLUMN flagged_count INT         NOT NULL DEFAULT 0;
ALTER TABLE questions ADD COLUMN created_by    BIGINT;
ALTER TABLE questions ADD COLUMN created_at    TIMESTAMPTZ NOT NULL DEFAULT now();

-- Seed topics -> new topic slugs + categories
UPDATE questions SET topic = 'java',          category = 'language'      WHERE topic IN ('java-core', 'java-concurrency');
UPDATE questions SET topic = 'spring-boot',   category = 'tech-stack'    WHERE topic IN ('spring-boot', 'jpa-hibernate');
UPDATE questions SET                          category = 'tech-stack'    WHERE topic = 'react';
UPDATE questions SET                          category = 'language'      WHERE topic = 'javascript';
UPDATE questions SET                          category = 'database'      WHERE topic = 'sql';
UPDATE questions SET topic = 'architecture',  category = 'architecture'  WHERE topic = 'microservices';
UPDATE questions SET                          category = 'system-design' WHERE topic = 'system-design';
UPDATE questions SET topic = 'aws',           category = 'cloud-devops'  WHERE topic = 'aws-devops';
UPDATE questions SET                          category = 'behavioral'    WHERE topic = 'behavioral';
UPDATE questions SET category = 'tech-stack' WHERE category IS NULL;
ALTER TABLE questions ALTER COLUMN category SET NOT NULL;

-- Generated questions get ids from a sequence; seed ids (1..56) stay as they are.
CREATE SEQUENCE questions_id_seq START WITH 10000 OWNED BY questions.id;
ALTER TABLE questions ALTER COLUMN id SET DEFAULT nextval('questions_id_seq');

CREATE INDEX idx_questions_topic_difficulty ON questions (topic, difficulty);
CREATE INDEX idx_questions_text_trgm ON questions USING gin (question_text gin_trgm_ops);

-- ---------------------------------------------------------------- attempts / sessions
ALTER TABLE attempts ADD COLUMN category TEXT;
UPDATE attempts SET topic = 'java'         WHERE topic IN ('java-core', 'java-concurrency');
UPDATE attempts SET topic = 'spring-boot'  WHERE topic = 'jpa-hibernate';
UPDATE attempts SET topic = 'architecture' WHERE topic = 'microservices';
UPDATE attempts SET topic = 'aws'          WHERE topic = 'aws-devops';
UPDATE attempts a SET category = q.category FROM questions q WHERE q.id = a.question_id;
CREATE INDEX idx_attempts_chat_created ON attempts (chat_id, created_at);

ALTER TABLE interview_sessions ADD COLUMN focus_category TEXT;

-- ---------------------------------------------------------------- profiles
CREATE TABLE user_profiles (
    chat_id         BIGINT PRIMARY KEY,
    display_name    TEXT,
    role            TEXT,                 -- FULL_STACK, BACKEND, FRONTEND, DEVOPS, PRODUCT
    level           TEXT,                 -- 0-2, 3-5, 5-8, 8+
    onboarding_step INT,                  -- null when onboarding is complete
    awaiting_input  TEXT,                 -- which step is waiting for typed "Other" text
    created_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at      TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE user_stack (
    id           BIGSERIAL PRIMARY KEY,
    chat_id      BIGINT NOT NULL REFERENCES user_profiles (chat_id) ON DELETE CASCADE,
    topic        TEXT   NOT NULL,          -- slug, e.g. react, spring-boot, kafka
    display_name TEXT   NOT NULL,
    category     TEXT   NOT NULL,          -- tech-stack | language | database | cloud-devops
    tier         INT    NOT NULL,          -- 1 primary, 2 secondary, 3 tertiary, 4+ other
    created_at   TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (chat_id, topic)
);
