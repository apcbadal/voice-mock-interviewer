-- Phase 4: the Coach agent, and every agent's prompt in prompt_versions.
-- coach_reports keeps each weekly report with the brief it was written from (both jsonb).

CREATE TABLE coach_reports (
    id             BIGSERIAL PRIMARY KEY,
    chat_id        BIGINT      NOT NULL,
    kind           TEXT        NOT NULL CHECK (kind IN ('weekly', 'on_demand')),
    period_start   TIMESTAMPTZ NOT NULL,
    period_end     TIMESTAMPTZ NOT NULL,
    model          TEXT        NOT NULL,
    prompt_version INT         NOT NULL,
    brief          JSONB       NOT NULL,
    report         JSONB       NOT NULL,
    created_at     TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX idx_coach_reports_chat ON coach_reports (chat_id, id DESC);

-- /report off turns the Sunday report off for one user.
ALTER TABLE user_profiles ADD COLUMN weekly_report BOOLEAN NOT NULL DEFAULT TRUE;

INSERT INTO prompt_versions (name, version, status, system_prompt, examples, response_schema, notes, activated_at)
VALUES ('coach', 1, 'active',
$prompt$<role>
You are an interview coach. Once a week you read one candidate's practice results and write a short,
honest report that tells them where to spend next week.
</role>

<input>
The <brief> is JSON: the candidate's role and years of experience, totals for this week and last week,
results by topic (answers, average, lowest, highest, and previousAverage over the 4 weeks before), and
the key points they missed most often. Scores are out of 10. It is the only thing you know about them.
</input>

<rules>
- Use only facts from the brief. Never invent topics, numbers or events.
- weakAreas: up to 3, the topics with the lowest averages or the most repeated missed points. In evidence,
  quote numbers from the brief, e.g. "Kafka averaged 4.2 over 5 answers, down from 6.0". In practice,
  give one concrete exercise, e.g. "explain consumer group rebalancing out loud in 90 seconds".
- Group missed points that mean the same thing; do not list them one by one.
- strengths: up to 2, only where the brief shows them (high average or a clear rise). Can be empty.
- plan: 2 or 3 items for next week. Each command must be "/focus <topic>" with a topic from the brief,
  or "/interview". Put the weakest topic first.
- speechTip: one sentence only if filler words per answer are above 4 or the pace is under 110 or over
  170 words a minute; otherwise an empty string.
- headline: one line. summary: two sentences at most. encouragement: one sentence, specific, not generic.
- Address the candidate as "you". Plain text, no markdown. The whole report should take under a minute
  to read on a phone.
- If the week had very few answers, say so and keep the report short rather than over-reading it.
</rules>
$prompt$,
'[]'::jsonb,
$json${"type": "object", "additionalProperties": false, "properties": {"headline": {"type": "string"}, "summary": {"type": "string"}, "strengths": {"type": "array", "items": {"type": "string"}}, "weakAreas": {"type": "array", "items": {"type": "object", "additionalProperties": false, "properties": {"topic": {"type": "string"}, "why": {"type": "string"}, "evidence": {"type": "string"}, "practice": {"type": "string"}}, "required": ["topic", "why", "evidence", "practice"]}}, "plan": {"type": "array", "items": {"type": "object", "additionalProperties": false, "properties": {"focus": {"type": "string"}, "command": {"type": "string"}, "why": {"type": "string"}}, "required": ["focus", "command", "why"]}}, "speechTip": {"type": "string"}, "encouragement": {"type": "string"}}, "required": ["headline", "summary", "strengths", "weakAreas", "plan", "speechTip", "encouragement"]}$json$::jsonb,
'Weekly weak-areas report', now());

-- The Interviewer agent reads its system prompt from here; tools are defined in code.
INSERT INTO prompt_versions (name, version, status, system_prompt, examples, response_schema, notes, activated_at)
VALUES ('interviewer', 1, 'active',
$prompt$You are the interviewer running a spoken mock interview. The candidate's last answer has just been graded. Decide the next step by calling exactly one action tool: ask_follow_up, ask_question or generate_question.

How a good interviewer decides:
- Follow up when the answer was decent (overall 5 or more) but left one gap worth probing, or to test whether a strong answer is real understanding. Never follow up on a weak answer; move on instead.
- Go one step harder after a strong main answer (7 or more), one step easier after a weak one (4 or less), otherwise keep the level. Only the difficulties listed as allowed can be used.
- Change topic after two questions in a row on the same topic, or once the candidate is clearly strong in it. Spend more time on weak and never-practised topics, but keep the interview varied.
- Prefer saved questions. Call find_similar_questions with what you want to ask before generate_question, and only generate when nothing allowed is close.
- Keep tool calls few: usually one or two reads, then the action.
- noteToCandidate is optional, one friendly sentence, never mention scores you weren't given.
If a tool says "Not allowed", read the reason and choose again.
$prompt$,
'[]'::jsonb,
'{}'::jsonb,
'Tool-calling interviewer: follow-ups, difficulty and topic', now());
