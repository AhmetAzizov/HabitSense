package com.azizov.habitsense.domain.ai.experiment

import com.azizov.habitsense.domain.ai.evaluation.PredictorEvaluation
import com.azizov.habitsense.domain.ai.model.CorrelationInsight
import com.azizov.habitsense.domain.ai.model.DayClusterInsight
import com.azizov.habitsense.domain.ai.model.HabitPredictionInsight

data class ExperimentOutputSummary(
    val resultType: String,
    val resolvedStrategyName: String,
    val fallbackUsed: Boolean,
    /** Values are String, Number, Boolean, or Map<String, Int>. */
    val details: Map<String, Any>
)

object ExperimentOutputSummarizer {
    fun summarize(strategyName: String, result: Any?): ExperimentOutputSummary {
        return when (result) {
            is HabitPredictionInsight -> {
                val resolved = result.strategyName
                val fallback = resolved != strategyName || result.fallbackHabitIds.isNotEmpty()
                val predictedCompleteCount = result.predictions.count { it.predictedComplete }
                ExperimentOutputSummary(
                    resultType = "HabitPredictionInsight",
                    resolvedStrategyName = resolved,
                    fallbackUsed = fallback,
                    details = mapOf(
                        "targetDate" to result.targetDateString,
                        "predictionCount" to result.predictions.size,
                        "predictedCompleteCount" to predictedCompleteCount,
                        "fallbackHabitCount" to result.fallbackHabitIds.size
                    )
                )
            }

            is DayClusterInsight -> {
                val resolved = result.strategyName
                val labelCounts = result.assignments
                    .groupingBy { it.label }
                    .eachCount()
                val details = buildMap<String, Any> {
                    put("assignmentCount", result.assignments.size)
                    put("clusterCount", result.clusterCount)
                    put("labelCounts", labelCounts)
                    result.iterations?.let { put("iterations", it) }
                    result.inertia?.let { put("inertia", it) }
                    result.converged?.let { put("converged", it) }
                }
                ExperimentOutputSummary(
                    resultType = "DayClusterInsight",
                    resolvedStrategyName = resolved,
                    fallbackUsed = resolved != strategyName,
                    details = details
                )
            }

            is CorrelationInsight -> {
                val resolved = result.strategyName
                ExperimentOutputSummary(
                    resultType = "CorrelationInsight",
                    resolvedStrategyName = resolved,
                    fallbackUsed = resolved != strategyName,
                    details = mapOf(
                        "pairCount" to result.pairwiseCorrelations.size,
                        "ruleCount" to result.associationRules.size
                    )
                )
            }

            is PredictorEvaluation -> {
                val resolved = result.strategyName
                ExperimentOutputSummary(
                    resultType = "PredictorEvaluation",
                    resolvedStrategyName = resolved,
                    fallbackUsed = result.fallbackDays > 0,
                    details = mapOf(
                        "sampleCount" to result.metrics.sampleCount,
                        "fallbackDays" to result.fallbackDays
                    )
                )
            }

            null -> ExperimentOutputSummary(
                resultType = "null",
                resolvedStrategyName = strategyName,
                fallbackUsed = false,
                details = emptyMap()
            )

            else -> ExperimentOutputSummary(
                resultType = result::class.simpleName ?: "unknown",
                resolvedStrategyName = strategyName,
                fallbackUsed = false,
                details = emptyMap()
            )
        }
    }
}
