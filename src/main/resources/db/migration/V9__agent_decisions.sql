-- One row per interviewer-agent decision: what it chose and every tool call it made (jsonb),
-- or why it fell back to the rule-based picker. Shown by /why; the raw material for agent evals later.
CREATE TABLE agent_decisions (
    id         BIGSERIAL PRIMARY KEY,
    chat_id    BIGINT      NOT NULL,
    session_id BIGINT      NOT NULL,
    attempt_id BIGINT      REFERENCES attempts (id) ON DELETE SET NULL,
    model      TEXT        NOT NULL,
    outcome    TEXT        NOT NULL CHECK (outcome IN ('follow_up', 'existing_question', 'new_question', 'fallback')),
    decision   JSONB,
    trace      JSONB       NOT NULL,
    rounds     INT         NOT NULL,
    millis     INT         NOT NULL,
    error      TEXT,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX idx_agent_decisions_chat ON agent_decisions (chat_id, id DESC);
