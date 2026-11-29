package com.apcbadal.interviewer.evals;

import java.time.Instant;
import java.util.Map;
import java.util.function.ToIntFunction;

import com.apcbadal.interviewer.grading.Grade;
import com.apcbadal.interviewer.grading.GradingRequest;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/** Value types for the golden set and eval runs. */
public final class EvalModel {

    private EvalModel() {
    }

    /** Your scores for one golden answer (eval_items.human_scores). */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record HumanScores(int correctness, int depth, int clarity, int overall) {
    }

    /** One golden answer (eval_items row). human is null until you score it. */
    public record EvalItem(long id, String slug, String source, GradingRequest request, HumanScores human) {
    }

    /** One eval run (eval_runs row), without the bulky per-answer results. */
    public record EvalRun(long id, long promptVersionId, int promptVersion, String model, String status,
                          String triggeredBy, int itemsTotal, int itemsFailed, String metricsJson,
                          Instant startedAt, Instant finishedAt) {
    }

    /** Pass/fail gates (app_settings key eval.thresholds). */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Thresholds(int minScoredItems, int maxFailedItems, double baselineTolerance,
                             Map<String, Gate> dimensions) {

        @JsonIgnoreProperties(ignoreUnknown = true)
        public record Gate(Double maxMae, Double minWithinOne, Double maxAbsBias, Double minPearson) {
        }
    }

    /** The four rubric dimensions, with how to read each from your scores and from a Grade. */
    public enum Dimension {
        OVERALL("overall", HumanScores::overall, Grade::overall),
        CORRECTNESS("correctness", HumanScores::correctness, Grade::correctness),
        DEPTH("depth", HumanScores::depth, Grade::depth),
        CLARITY("clarity", HumanScores::clarity, Grade::clarity);

        private final String key;
        private final ToIntFunction<HumanScores> human;
        private final ToIntFunction<Grade> model;

        Dimension(String key, ToIntFunction<HumanScores> human, ToIntFunction<Grade> model) {
            this.key = key;
            this.human = human;
            this.model = model;
        }

        public String key() { return key; }
        public int human(HumanScores h) { return human.applyAsInt(h); }
        public int model(Grade g) { return model.applyAsInt(g); }
    }
}
