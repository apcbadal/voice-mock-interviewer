-- Public user ids, semantic duplicate detection (pgvector + Gemini embeddings) and account lifecycle.

CREATE EXTENSION IF NOT EXISTS vector;   -- needs the pgvector/pgvector Postgres image

-- ---------------------------------------------------------------- users
ALTER TABLE user_profiles ADD COLUMN user_id        UUID        NOT NULL DEFAULT gen_random_uuid();
ALTER TABLE user_profiles ADD COLUMN active         BOOLEAN     NOT NULL DEFAULT TRUE;
ALTER TABLE user_profiles ADD COLUMN inactive_since TIMESTAMPTZ;
ALTER TABLE user_profiles ADD CONSTRAINT uq_user_profiles_user_id UNIQUE (user_id);
CREATE INDEX idx_user_profiles_inactive ON user_profiles (active, inactive_since);

-- ---------------------------------------------------------------- question embeddings
-- gemini-embedding-001 reduced to 768 dimensions (Matryoshka); cosine distance.
ALTER TABLE questions ADD COLUMN embedding vector(768);
CREATE INDEX idx_questions_embedding ON questions USING hnsw (embedding vector_cosine_ops);

-- ---------------------------------------------------------------- repeats
CREATE INDEX idx_attempts_chat_question ON attempts (chat_id, question_id, created_at);
