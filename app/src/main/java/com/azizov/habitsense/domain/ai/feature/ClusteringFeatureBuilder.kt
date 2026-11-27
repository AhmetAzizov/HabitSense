package com.azizov.habitsense.domain.ai.feature

import com.azizov.habitsense.domain.model.ClusteringFeatureSchema
import com.azizov.habitsense.domain.model.DailyData
import kotlin.math.sqrt

class ClusteringFeatureBuilder {
    /**
     * Raw features per day in [ClusteringFeatureSchema.FEATURE_NAMES] order.
     * Missing mood is imputed with the mean logged mood of [days] ([ClusteringFeatureSchema.DEFAULT_MOOD] if none is logged).
     */
    fun buildAll(days: List<DailyData>): List<FloatArray> {
        if (days.isEmpty()) return emptyList()
        val imputedMood = imputedMoodForRun(days)
        return days.map { day ->
            floatArrayOf(
                (day.mood?.toFloat() ?: imputedMood),
                day.expenseTotal.toFloat(),
                day.expenseCount.toFloat(),
                day.activeHabitCompletionRate()
            )
        }
    }

    /** [buildAll], then z-score each column over [days] using population SD; a column with SD 0 becomes all 0f. */
    fun buildStandardized(days: List<DailyData>): List<FloatArray> {
        val raw = buildAll(days)
        if (raw.isEmpty()) return emptyList()
        val dim = ClusteringFeatureSchema.DIMENSION
        val means = DoubleArray(dim)
        val colValues = Array(dim) { DoubleArray(raw.size) }
        raw.forEachIndexed { rowIndex, row ->
            for (col in 0 until dim) {
                colValues[col][rowIndex] = row[col].toDouble()
            }
        }
        for (col in 0 until dim) {
            means[col] = colValues[col].average()
        }
        val stdDevs = DoubleArray(dim)
        for (col in 0 until dim) {
            val mean = means[col]
            val variance = colValues[col].map { (it - mean) * (it - mean) }.average()
            stdDevs[col] = sqrt(variance)
        }
        return raw.mapIndexed { rowIndex, row ->
            FloatArray(dim) { col ->
                if (stdDevs[col] == 0.0) {
                    0f
                } else {
                    ((colValues[col][rowIndex] - means[col]) / stdDevs[col]).toFloat()
                }
            }
        }
    }

    private fun imputedMoodForRun(days: List<DailyData>): Float {
        val logged = days.mapNotNull { it.mood }
        return if (logged.isEmpty()) {
            ClusteringFeatureSchema.DEFAULT_MOOD
        } else {
            logged.average().toFloat()
        }
    }
}
