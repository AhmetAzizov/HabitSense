package com.azizov.habitsense.domain.ai.experiment

import com.azizov.habitsense.domain.ai.evaluation.PredictionMetricsResult
import com.azizov.habitsense.domain.ai.evaluation.PredictorEvaluation
import com.azizov.habitsense.domain.ai.model.AssociationRule
import com.azizov.habitsense.domain.ai.model.CorrelationInsight
import com.azizov.habitsense.domain.ai.model.CorrelationPair
import com.azizov.habitsense.domain.ai.model.DayClusterAssignment
import com.azizov.habitsense.domain.ai.model.DayClusterInsight
import com.azizov.habitsense.domain.ai.model.HabitPrediction
import com.azizov.habitsense.domain.ai.model.HabitPredictionInsight
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExperimentOutputSummarizerTest {
    private val metrics = PredictionMetricsResult(
        sampleCount = 10,
        baseRate = 0.5f,
        accuracy = 0.6f,
        balancedAccuracy = 0.55f,
        auc = 0.7f,
        brier = 0.2f,
        predictedCompleteShare = 0.4f
    )

    @Test
    fun habitPredictionInsight_partialFallbackByHabitIds() {
        val insight = HabitPredictionInsight(
            targetDateString = "2026-01-15",
            predictions = listOf(HabitPrediction(1L, 0.5f, true)),
            strategyName = "TfliteHabitPredictor",
            strategyVersion = "1.0",
            fallbackHabitIds = listOf(2L)
        )
        val summary = ExperimentOutputSummarizer.summarize("TfliteHabitPredictor", insight)
        assertEquals("TfliteHabitPredictor", summary.resolvedStrategyName)
        assertTrue(summary.fallbackUsed)
        assertEquals(1, summary.details["fallbackHabitCount"])
    }

    @Test
    fun habitPredictionInsight_fullFallbackByName() {
        val insight = HabitPredictionInsight(
            targetDateString = "2026-01-15",
            predictions = emptyList(),
            strategyName = "TfliteHabitPredictor(Fallback)",
            strategyVersion = "1.0"
        )
        val summary = ExperimentOutputSummarizer.summarize("TfliteHabitPredictor", insight)
        assertTrue(summary.fallbackUsed)
    }

    @Test
    fun dayClusterInsight_countsLabels() {
        val insight = DayClusterInsight(
            assignments = listOf(
                DayClusterAssignment("2026-01-01", 0, "low", 0.1f),
                DayClusterAssignment("2026-01-02", 1, "high", 0.2f)
            ),
            clusterCount = 2,
            strategyName = "KMeans",
            strategyVersion = "1.0"
        )
        val summary = ExperimentOutputSummarizer.summarize("KMeans", insight)
        assertFalse(summary.fallbackUsed)
        @Suppress("UNCHECKED_CAST")
        val labelCounts = summary.details["labelCounts"] as Map<String, Int>
        assertEquals(1, labelCounts["low"])
        assertEquals(1, labelCounts["high"])
    }

    @Test
    fun dayClusterInsight_includesKMeansDiagnosticsWhenPresent() {
        val insight = DayClusterInsight(
            assignments = listOf(DayClusterAssignment("2026-01-01", 0, "Cluster0", 0.1f)),
            clusterCount = 1,
            strategyName = "KMeans",
            strategyVersion = "2.0",
            iterations = 3,
            inertia = 1.5,
            converged = true
        )
        val summary = ExperimentOutputSummarizer.summarize("KMeans", insight)
        assertEquals(3, summary.details["iterations"])
        assertEquals(1.5, summary.details["inertia"])
        assertEquals(true, summary.details["converged"])
    }

    @Test
    fun dayClusterInsight_omitsKMeansDiagnosticsWhenNull() {
        val insight = DayClusterInsight(
            assignments = listOf(DayClusterAssignment("2026-01-01", 0, "BalancedDay", 0f)),
            clusterCount = 1,
            strategyName = "HeuristicRules",
            strategyVersion = "2.0"
        )
        val summary = ExperimentOutputSummarizer.summarize("HeuristicRules", insight)
        assertFalse(summary.details.containsKey("iterations"))
        assertFalse(summary.details.containsKey("inertia"))
        assertFalse(summary.details.containsKey("converged"))
    }

    @Test
    fun correlationInsight_pairAndRuleCounts() {
        val insight = CorrelationInsight(
            pairwiseCorrelations = listOf(
                CorrelationPair("a", "b", 0.5f, "medium")
            ),
            associationRules = listOf(
                AssociationRule(listOf("a"), listOf("b"), 0.1f, 0.2f, 1.1f)
            ),
            strategyName = "Apriori",
            strategyVersion = "1.0"
        )
        val summary = ExperimentOutputSummarizer.summarize("Apriori", insight)
        assertEquals(1, summary.details["pairCount"])
        assertEquals(1, summary.details["ruleCount"])
    }

    @Test
    fun predictorEvaluation_fallbackFromDays() {
        val evaluation = PredictorEvaluation(
            strategyName = "TfliteHabitPredictor",
            strategyVersion = "1.0",
            metrics = metrics,
            fallbackDays = 2
        )
        val summary = ExperimentOutputSummarizer.summarize("TfliteHabitPredictor", evaluation)
        assertTrue(summary.fallbackUsed)
        assertEquals(2, summary.details["fallbackDays"])
    }

    @Test
    fun nullResult() {
        val summary = ExperimentOutputSummarizer.summarize("X", null)
        assertEquals("null", summary.resultType)
        assertFalse(summary.fallbackUsed)
    }

    @Test
    fun unknownResultType() {
        val summary = ExperimentOutputSummarizer.summarize("X", 42)
        assertEquals("Int", summary.resultType)
    }
}
