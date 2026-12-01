package com.azizov.habitsense.domain.ai

import com.azizov.habitsense.domain.model.DailyData

/** Shared high-spend rule for HeuristicDayClusterer and AprioriCorrelationAnalyzer. */
object SpendThreshold {
    /**
     * Median of daily [DailyData.expenseTotal] over [dailyData] (days with no expenses count as 0.0); 0.0 when empty.
     * When that median is 0.0 (most days have no expenses), falls back to the median of days with expenses,
     * so a sparse spender's every purchase is not high spend.
     * With a single day, the median equals that day's total, so [isHighSpend] is false for that day alone.
     */
    fun highSpendThreshold(dailyData: List<DailyData>): Double {
        if (dailyData.isEmpty()) return 0.0
        val totals = dailyData.map { it.expenseTotal }
        val allDaysMedian = median(totals)
        if (allDaysMedian > 0.0) return allDaysMedian
        val spendDays = totals.filter { it > 0.0 }
        return if (spendDays.isEmpty()) 0.0 else median(spendDays)
    }

    private fun median(values: List<Double>): Double {
        val sorted = values.sorted()
        val mid = sorted.size / 2
        return if (sorted.size % 2 == 1) {
            sorted[mid]
        } else {
            (sorted[mid - 1] + sorted[mid]) / 2.0
        }
    }

    fun isHighSpend(day: DailyData, threshold: Double): Boolean = day.expenseTotal > threshold
}
