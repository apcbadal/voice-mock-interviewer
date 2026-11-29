package com.apcbadal.interviewer.evals;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.apcbadal.interviewer.evals.EvalMetrics.Stats;
import com.apcbadal.interviewer.evals.EvalModel.Dimension;
import com.apcbadal.interviewer.evals.EvalModel.Thresholds;

class EvalGatesTest {

    private static final Thresholds T = new Thresholds(20, 1, 0.3, Map.of(
            "overall", new Thresholds.Gate(1.25, 0.70, 1.0, 0.70)));

    private static Map<Dimension, Stats> stats(Stats overall) {
        Map<Dimension, Stats> m = new LinkedHashMap<>();
        for (Dimension d : Dimension.values()) {
            m.put(d, d == Dimension.OVERALL ? overall : new Stats(0, Double.NaN, Double.NaN, Double.NaN, Double.NaN, Double.NaN));
        }
        return m;
    }

    @Test
    void goodAgreementPasses() {
        assertEquals(List.of(), EvalService.gates(stats(new Stats(25, 0.8, 0.88, 0.4, 0.2, 0.9)), 0, T));
    }

    @Test
    void eachGateCanFail() {
        List<String> f = EvalService.gates(stats(new Stats(25, 1.9, 0.5, 0.1, 1.6, 0.4)), 3, T);
        assertEquals(5, f.size(), f.toString());
        assertTrue(f.get(0).contains("grading calls failed"));
        assertTrue(f.stream().anyMatch(s -> s.contains("too generous")));
    }

    @Test
    void missingCorrelationFails() {
        List<String> f = EvalService.gates(stats(new Stats(25, 0.5, 0.9, 0.5, 0.0, Double.NaN)), 0, T);
        assertTrue(f.stream().anyMatch(s -> s.contains("correlation")), f.toString());
    }
}
