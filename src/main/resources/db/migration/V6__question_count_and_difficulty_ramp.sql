-- Interviews of 1-50 questions, chosen per interview and remembered per user; adaptive difficulty.

ALTER TABLE interview_sessions ADD COLUMN total_questions INT  NOT NULL DEFAULT 5;
ALTER TABLE interview_sessions ADD COLUMN difficulty      TEXT;            -- current rung: easy | medium | hard

ALTER TABLE user_profiles ADD COLUMN default_question_count INT NOT NULL DEFAULT 5;
ALTER TABLE user_profiles ADD COLUMN pending_focus          TEXT;          -- /interview <focus> waiting for a count
