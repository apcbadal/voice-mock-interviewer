package com.apcbadal.interviewer.evals;

/** Agreement between human scores and model scores for one rubric dimension. */
public final class EvalMetrics {

    /**
     * @param n         number of answers compared
     * @param mae       mean absolute error, in score points
     * @param withinOne share of answers where the model is within 1 point of the human
     * @param exact     share of exact matches
     * @param bias      mean of (model - human); positive means the model grades too generously
     * @param pearson   correlation between the two score lists; NaN when either list has no spread
     */
    public record Stats(int n, double mae, double withinOne, double exact, double bias, double pearson) {
    }

    private EvalMetrics() {
    }

    public static Stats compute(int[] human, int[] model) {
        if (human.length != model.length) {
            throw new IllegalArgumentException("human and model score lists differ in length");
        }
        int n = human.length;
        if (n == 0) {
            return new Stats(0, Double.NaN, Double.NaN, Double.NaN, Double.NaN, Double.NaN);
        }
        double absSum = 0;
        double diffSum = 0;
        int withinOne = 0;
        int exact = 0;
        for (int i = 0; i < n; i++) {
            int diff = model[i] - human[i];
            absSum += Math.abs(diff);
            diffSum += diff;
            if (Math.abs(diff) <= 1) {
                withinOne++;
            }
            if (diff == 0) {
                exact++;
            }
        }
        return new Stats(n, absSum / n, (double) withinOne / n, (double) exact / n, diffSum / n,
                pearson(human, model));
    }

    static double pearson(int[] x, int[] y) {
        int n = x.length;
        double mx = 0;
        double my = 0;
        for (int i = 0; i < n; i++) {
            mx += x[i];
            my += y[i];
        }
        mx /= n;
        my /= n;
        double cov = 0;
        double vx = 0;
        double vy = 0;
        for (int i = 0; i < n; i++) {
            double dx = x[i] - mx;
            double dy = y[i] - my;
            cov += dx * dy;
            vx += dx * dx;
            vy += dy * dy;
        }
        if (vx == 0 || vy == 0) {
            return Double.NaN;
        }
        return cov / Math.sqrt(vx * vy);
    }
}
