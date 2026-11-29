-- Rubric v2: correctness / depth / clarity / overall.
-- Old attempts keep their coverage and structure scores; new attempts leave them empty.
ALTER TABLE attempts
    ADD COLUMN correctness    INT,
    ADD COLUMN depth          INT,
    ADD COLUMN covered_points TEXT[],
    ADD COLUMN prompt_version INT;   -- grader prompt version that scored it; NULL = old built-in prompt

ALTER TABLE attempts
    ALTER COLUMN coverage DROP NOT NULL,
    ALTER COLUMN structure DROP NOT NULL;
