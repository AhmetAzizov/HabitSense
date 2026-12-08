package com.azizov.habitsense.domain.ai

import com.azizov.habitsense.domain.ai.model.DayClusterInsight
import com.azizov.habitsense.domain.model.DailyData
import kotlin.math.sqrt

enum class DayTrait { HIGH_MOOD, LOW_MOOD, HIGH_SPEND, LOW_SPEND, HIGH_COMPLETION, LOW_COMPLETION }

data class DayTypeProfile(
    val clusterId: Int,
    /** Raw strategy label, e.g. "Cluster2" / "BalancedDay". */
    val label: String,
    val dayCount: Int,
    /** Over days in the cluster with mood != null; null if none. */
    val averageMood: Float?,
    /** expenseTotal over all matched days in the cluster (0 counts). */
    val averageSpend: Double,
    /** activeHabitCompletionRate() over days with active habits; null if none. */
    val averageCompletion: Float?,
    /** Order: mood trait, spend trait, completion trait. */
    val traits: List<DayTrait>,
)

/**
 * Descriptive only: summarizes raw per-cluster averages and how far they sit from the
 * window average. It does not change assignments and does not read centroids.
 */
object DayTypeSummarizer {
    const val TRAIT_SD_FRACTION = 0.5

    private class Stats(val mean: Double, val sd: Double)

    fun summarize(insight: DayClusterInsight, dailyData: List<DailyData>): List<DayTypeProfile> {
        if (insight.assignments.isEmpty()) return emptyList()
        val byDate = dailyData.associateBy { it.dateString }
        // Window statistics use the same days the cluster means can use: assigned days only.
        val matched = insight.assignments.mapNotNull { byDate[it.dateString] }

        val windowMood = stats(matched.mapNotNull { it.mood?.toDouble() })
        val windowSpend = stats(matched.map { it.expenseTotal })
        val windowCompletion = stats(
            matched.filter { it.activeHabitIds.isNotEmpty() }
                .map { it.activeHabitCompletionRate().toDouble() }
        )

        return insight.assignments
            .groupBy { it.clusterId }
            .map { (clusterId, assignments) ->
                val days = assignments.mapNotNull { byDate[it.dateString] }
                val moods = days.mapNotNull { it.mood?.toDouble() }
                val completions = days.filter { it.activeHabitIds.isNotEmpty() }
                    .map { it.activeHabitCompletionRate().toDouble() }
                val moodMean = moods.takeIf { it.isNotEmpty() }?.average()
                val completionMean = completions.takeIf { it.isNotEmpty() }?.average()
                val spendMean = if (days.isEmpty()) 0.0 else days.sumOf { it.expenseTotal } / days.size

                val traits = buildList {
                    trait(moodMean, windowMood, DayTrait.HIGH_MOOD, DayTrait.LOW_MOOD)?.let(::add)
                    trait(spendMean.takeIf { days.isNotEmpty() }, windowSpend, DayTrait.HIGH_SPEND, DayTrait.LOW_SPEND)
                        ?.let(::add)
                    trait(completionMean, windowCompletion, DayTrait.HIGH_COMPLETION, DayTrait.LOW_COMPLETION)
                        ?.let(::add)
                }

                DayTypeProfile(
                    clusterId = clusterId,
                    label = assignments.first().label,
                    dayCount = assignments.size,
                    averageMood = moodMean?.toFloat(),
                    averageSpend = spendMean,
                    averageCompletion = completionMean?.toFloat(),
                    traits = traits,
                )
            }
            .sortedWith(compareByDescending<DayTypeProfile> { it.dayCount }.thenBy { it.clusterId })
    }

    private fun stats(values: List<Double>): Stats? {
        if (values.isEmpty()) return null
        val mean = values.average()
        val variance = values.sumOf { (it - mean) * (it - mean) } / values.size
        return Stats(mean, sqrt(variance))
    }

    private fun trait(clusterMean: Double?, window: Stats?, high: DayTrait, low: DayTrait): DayTrait? {
        if (clusterMean == null || window == null || window.sd <= 0.0) return null
        val diff = clusterMean - window.mean
        return when {
            diff >= TRAIT_SD_FRACTION * window.sd -> high
            diff <= -TRAIT_SD_FRACTION * window.sd -> low
            else -> null
        }
    }
}
