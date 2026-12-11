package com.azizov.habitsense.domain.ai.evaluation

import kotlin.math.sqrt

data class PredictionSample(
    val label: Boolean,
    val probability: Float,
    /** The predictor's own decision ([com.azizov.habitsense.domain.ai.model.HabitPrediction.predictedComplete]); threshold metrics use this, not [probability]. */
    val predicted: Boolean,
    /** Target day and habit, filled by [HabitPredictionEvaluator.collectSamples]; metrics ignore them. */
    val targetDate: String = "",
    val habitId: Long = 0L
)

fun PredictionMetricsResult.toQualityMetrics(): Map<String, Double> = buildMap {
    put("sampleCount", sampleCount.toDouble())
    put("baseRate", baseRate.toDouble())
    put("accuracy", accuracy.toDouble())
    put("balancedAccuracy", balancedAccuracy.toDouble())
    auc?.let { put("auc", it.toDouble()) }
    put("brier", brier.toDouble())
    put("predictedCompleteShare", predictedCompleteShare.toDouble())
}

data class PredictionMetricsResult(
    val sampleCount: Int,
    val baseRate: Float,
    val accuracy: Float,
    val balancedAccuracy: Float,
    val auc: Float?,
    val brier: Float,
    val predictedCompleteShare: Float
)

object PredictionMetrics {
    fun compute(samples: List<PredictionSample>): PredictionMetricsResult {
        if (samples.isEmpty()) {
            return PredictionMetricsResult(
                sampleCount = 0,
                baseRate = 0f,
                accuracy = 0f,
                balancedAccuracy = 0f,
                auc = null,
                brier = 0f,
                predictedCompleteShare = 0f
            )
        }

        val labels = samples.map { it.label }
        val probabilities = samples.map { it.probability.coerceIn(0f, 1f) }
        val predictions = samples.map { it.predicted }

        val positiveCount = labels.count { it }
        val baseRate = positiveCount.toFloat() / labels.size

        var correct = 0
        var truePositive = 0
        var falseNegative = 0
        var trueNegative = 0
        var falsePositive = 0
        labels.forEachIndexed { index, label ->
            val predicted = predictions[index]
            if (predicted == label) correct++
            when {
                label && predicted -> truePositive++
                label && !predicted -> falseNegative++
                !label && !predicted -> trueNegative++
                else -> falsePositive++
            }
        }

        val recallPositive = if (positiveCount == 0) 0f else truePositive.toFloat() / positiveCount
        val negativeCount = labels.size - positiveCount
        val recallNegative = if (negativeCount == 0) 0f else trueNegative.toFloat() / negativeCount
        val balancedAccuracy = (recallPositive + recallNegative) / 2f

        val accuracy = correct.toFloat() / labels.size
        val brier = labels.indices
            .map { index ->
                val target = if (labels[index]) 1f else 0f
                val diff = probabilities[index] - target
                diff * diff
            }
            .average()
            .toFloat()
        val predictedCompleteShare = predictions.count { it }.toFloat() / predictions.size

        return PredictionMetricsResult(
            sampleCount = samples.size,
            baseRate = baseRate,
            accuracy = accuracy,
            balancedAccuracy = balancedAccuracy,
            auc = rankAuc(labels, probabilities),
            brier = brier,
            predictedCompleteShare = predictedCompleteShare
        )
    }

    /**
     * Rank-based AUC with average ranks for tied scores (same convention as validation tooling).
     */
    internal fun rankAuc(labels: List<Boolean>, scores: List<Float>): Float? {
        require(labels.size == scores.size)
        if (labels.size < 2) return null

        val positiveCount = labels.count { it }
        val negativeCount = labels.size - positiveCount
        if (positiveCount == 0 || negativeCount == 0) return null

        val indexed = scores.withIndex().sortedWith(compareBy({ it.value }, { it.index }))
        val ranks = FloatArray(scores.size)
        var position = 0
        while (position < indexed.size) {
            var end = position
            while (end + 1 < indexed.size && indexed[end + 1].value == indexed[position].value) {
                end++
            }
            val averageRank = (position + end + 2) / 2f
            for (i in position..end) {
                ranks[indexed[i].index] = averageRank
            }
            position = end + 1
        }

        val positiveRankSum = labels.indices.filter { labels[it] }.sumOf { ranks[it].toDouble() }
        val positives = positiveCount.toDouble()
        val auc = (positiveRankSum - positives * (positives + 1.0) / 2.0) / (positives * negativeCount)
        return auc.toFloat().coerceIn(0f, 1f)
    }
}

data class MetricSummary(
    val mean: Float,
    val stdDev: Float,
    val min: Float,
    val max: Float
)

object MetricSummaries {
    fun summarize(values: List<Float>): MetricSummary {
        require(values.isNotEmpty())
        val mean = values.average().toFloat()
        if (values.size == 1) {
            return MetricSummary(mean = mean, stdDev = 0f, min = mean, max = mean)
        }
        val variance = values
            .map { value -> (value - mean) * (value - mean) }
            .sum() / (values.size - 1)
        return MetricSummary(
            mean = mean,
            stdDev = sqrt(variance),
            min = values.min(),
            max = values.max()
        )
    }

    fun seedsWhereFirstBeatsSecond(first: List<Float>, second: List<Float>): Int {
        require(first.size == second.size)
        return first.indices.count { index -> first[index] > second[index] }
    }
}
