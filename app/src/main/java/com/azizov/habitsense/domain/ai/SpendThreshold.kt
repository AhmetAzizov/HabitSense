package com.azizov.habitsense.domain.ai

import com.azizov.habitsense.domain.model.DailyData

/** Shared high-spend rule for HeuristicDayClusterer and AprioriCorrelationAnalyzer. */
object SpendThreshold {
    /**
     * Median of daily [DailyData.expenseTotal] over [dailyData] (days with no expenses count as 0.0); 0.0 when empty.
     * With a single day, the median equals that day's total, so [isHighSpend] is false for that day alone.
     */
    fun highSpendThreshold(dailyData: List<DailyData>): Double {
        if (dailyData.isEmpty()) return 0.0
        val sorted = dailyData.map { it.expenseTotal }.sorted()
        val mid = sorted.size / 2
        return if (sorted.size % 2 == 1) {
            sorted[mid]
        } else {
            (sorted[mid - 1] + sorted[mid]) / 2.0
        }
    }

    /** A day is high-spend when its total is strictly above [threshold]. */
    fun isHighSpend(day: DailyData, threshold: Double): Boolean = day.expenseTotal > threshold
}
