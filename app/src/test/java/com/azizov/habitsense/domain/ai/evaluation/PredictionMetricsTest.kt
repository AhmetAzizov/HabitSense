package com.azizov.habitsense.domain.ai.evaluation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PredictionMetricsTest {
    private fun sample(label: Boolean, probability: Float) =
        PredictionSample(label, probability, predicted = probability >= 0.5f)

    @Test
    fun thresholdMetrics_usePredictorDecision_notProbability() {
        // A predictor with a 0.3 threshold: 0.4 is "complete", 0.2 is "missed".
        val samples = listOf(
            PredictionSample(true, 0.4f, predicted = true),
            PredictionSample(false, 0.2f, predicted = false)
        )
        val metrics = PredictionMetrics.compute(samples)
        assertEquals(1f, metrics.accuracy, 0.0001f)
        assertEquals(1f, metrics.balancedAccuracy, 0.0001f)
        assertEquals(0.5f, metrics.predictedCompleteShare, 0.0001f)
        val expectedBrier = ((0.4f - 1f) * (0.4f - 1f) + 0.2f * 0.2f) / 2f
        assertEquals(expectedBrier, metrics.brier, 0.0001f)
    }

    @Test
    fun perfectRanking_givesAucOne() {
        val samples = listOf(
            sample(true, 0.9f),
            sample(true, 0.8f),
            sample(false, 0.2f),
            sample(false, 0.1f)
        )
        val metrics = PredictionMetrics.compute(samples)
        assertEquals(1f, metrics.auc!!, 0.0001f)
        assertEquals(1f, metrics.accuracy, 0.0001f)
    }

    @Test
    fun allTiedScores_giveAucHalf() {
        val samples = listOf(
            sample(true, 0.5f),
            sample(true, 0.5f),
            sample(false, 0.5f),
            sample(false, 0.5f)
        )
        val metrics = PredictionMetrics.compute(samples)
        assertEquals(0.5f, metrics.auc!!, 0.0001f)
    }

    @Test
    fun mixedTies_countTiedPairsAsHalf() {
        val samples = listOf(
            sample(true, 0.7f),
            sample(true, 0.7f),
            sample(false, 0.3f),
            sample(false, 0.7f)
        )
        // 4 positive-negative pairs: 2 ranked correctly, 2 tied -> (2 + 2 * 0.5) / 4.
        val metrics = PredictionMetrics.compute(samples)
        assertEquals(0.75f, metrics.auc!!, 0.0001f)
    }

    @Test
    fun auc_staysCorrectForLargeSampleCounts() {
        val labels = List(120_000) { index -> index % 5 != 0 }
        val scores = labels.map { label -> if (label) 0.9f else 0.1f }
        assertEquals(1f, PredictionMetrics.rankAuc(labels, scores)!!, 0.0001f)
        assertEquals(0f, PredictionMetrics.rankAuc(labels, scores.map { 1f - it })!!, 0.0001f)
    }

    @Test
    fun constantCompleteClassifier_balancedAccuracyIsHalf() {
        val samples = listOf(
            sample(true, 0.99f),
            sample(true, 0.99f),
            sample(false, 0.99f)
        )
        val metrics = PredictionMetrics.compute(samples)
        assertEquals(0.5f, metrics.balancedAccuracy, 0.0001f)
        assertEquals(1f, metrics.predictedCompleteShare, 0.0001f)
        assertEquals(2f / 3f, metrics.accuracy, 0.0001f)
    }

    @Test
    fun singleClassLabels_returnNullAuc() {
        val onlyComplete = listOf(
            sample(true, 0.2f),
            sample(true, 0.9f)
        )
        assertNull(PredictionMetrics.compute(onlyComplete).auc)
    }

    @Test
    fun brier_matchesHandCalculation() {
        val samples = listOf(
            sample(true, 0.8f),
            sample(false, 0.6f)
        )
        val metrics = PredictionMetrics.compute(samples)
        val expected = ((0.8f - 1f) * (0.8f - 1f) + (0.6f - 0f) * (0.6f - 0f)) / 2f
        assertEquals(expected, metrics.brier, 0.0001f)
    }

    @Test
    fun toQualityMetrics_containsExpectedKeys_omitsNullAuc() {
        val withAuc = PredictionMetricsResult(
            sampleCount = 10,
            baseRate = 0.5f,
            accuracy = 0.6f,
            balancedAccuracy = 0.55f,
            auc = 0.7f,
            brier = 0.2f,
            predictedCompleteShare = 0.4f
        )
        val keys = withAuc.toQualityMetrics().keys
        assertEquals(
            setOf(
                "sampleCount",
                "baseRate",
                "accuracy",
                "balancedAccuracy",
                "auc",
                "brier",
                "predictedCompleteShare"
            ),
            keys
        )

        val noAuc = withAuc.copy(auc = null)
        assertEquals(6, noAuc.toQualityMetrics().size)
        assertTrue(!noAuc.toQualityMetrics().containsKey("auc"))
    }

    @Test
    fun metricSummary_meanStdMinMax() {
        val summary = MetricSummaries.summarize(listOf(0.8f, 0.9f, 1.0f))
        assertEquals(0.9f, summary.mean, 0.0001f)
        assertEquals(0.1f, summary.stdDev, 0.0001f)
        assertEquals(0.8f, summary.min, 0.0001f)
        assertEquals(1.0f, summary.max, 0.0001f)
        assertEquals(2, MetricSummaries.seedsWhereFirstBeatsSecond(listOf(0.9f, 0.7f, 0.6f), listOf(0.8f, 0.8f, 0.5f)))
    }
}
