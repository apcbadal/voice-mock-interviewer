package com.apcbadal.interviewer.evals;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** Runs with the normal unit tests: no API calls. */
class EvalMetricsTest {

    @Test
    void perfectAgreement() {
        var s = EvalMetrics.compute(new int[] {2, 5, 8}, new int[] {2, 5, 8});
        assertEquals(0.0, s.mae(), 1e-9);
        assertEquals(1.0, s.withinOne(), 1e-9);
        assertEquals(1.0, s.exact(), 1e-9);
        assertEquals(0.0, s.bias(), 1e-9);
        assertEquals(1.0, s.pearson(), 1e-9);
    }

    @Test
    void generousModelShowsPositiveBias() {
        // model is 1 point higher on two answers and 3 higher on one
        var s = EvalMetrics.compute(new int[] {3, 5, 7}, new int[] {4, 6, 10});
        assertEquals(5.0 / 3, s.mae(), 1e-9);
        assertEquals(2.0 / 3, s.withinOne(), 1e-9);
        assertEquals(0.0, s.exact(), 1e-9);
        assertEquals(5.0 / 3, s.bias(), 1e-9);
        assertTrue(s.pearson() > 0.9);
    }

    @Test
    void noSpreadGivesNaNCorrelation() {
        var s = EvalMetrics.compute(new int[] {6, 6, 6}, new int[] {5, 7, 6});
        assertTrue(Double.isNaN(s.pearson()));
    }

    @Test
    void emptyInput() {
        assertEquals(0, EvalMetrics.compute(new int[0], new int[0]).n());
    }
}
