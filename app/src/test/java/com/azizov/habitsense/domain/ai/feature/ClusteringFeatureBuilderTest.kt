package com.azizov.habitsense.domain.ai.feature

import com.azizov.habitsense.domain.model.ClusteringFeatureSchema
import com.azizov.habitsense.domain.model.DailyData
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.sqrt

class ClusteringFeatureBuilderTest {
    private fun day(date: String, mood: Int?, expenseTotal: Double = 0.0) = DailyData(
        dateString = date,
        habitCompletionById = mapOf(1L to true),
        activeHabitIds = setOf(1L),
        mood = mood,
        expenseTotal = expenseTotal,
        expenseCount = 1
    )

    @Test
    fun imputesMissingMoodWithRunMean() {
        val days = listOf(
            day("2026-07-01", 2),
            day("2026-07-02", null),
            day("2026-07-03", 4)
        )
        val built = ClusteringFeatureBuilder().buildAll(days)
        assertEquals(3.0f, built[1][0], 0.0001f)
    }

    @Test
    fun allMoodsNullUsesDefault() {
        val days = listOf(
            day("2026-07-01", null),
            day("2026-07-02", null)
        )
        val built = ClusteringFeatureBuilder().buildAll(days)
        built.forEach { row ->
            assertEquals(ClusteringFeatureSchema.DEFAULT_MOOD, row[0], 0.0001f)
        }
    }

    @Test
    fun buildStandardized_nonConstantColumnsZScored() {
        val days = listOf(
            day("2026-07-01", 1, 10.0).copy(habitCompletionById = mapOf(1L to true), activeHabitIds = setOf(1L)),
            day("2026-07-02", 3, 50.0).copy(habitCompletionById = mapOf(1L to false), activeHabitIds = setOf(1L)),
            day("2026-07-03", 5, 100.0).copy(habitCompletionById = mapOf(1L to true), activeHabitIds = setOf(1L))
        )
        val daysWithCounts = days.mapIndexed { index, d ->
            d.copy(expenseCount = index + 1)
        }
        val built = ClusteringFeatureBuilder().buildStandardized(daysWithCounts)
        for (col in 0 until ClusteringFeatureSchema.DIMENSION) {
            val values = built.map { it[col].toDouble() }
            val mean = values.average()
            val sd = sqrt(values.map { (it - mean) * (it - mean) }.average())
            assertEquals(0.0, mean, 0.01)
            assertEquals(1.0, sd, 0.05)
        }
    }

    @Test
    fun buildStandardized_constantColumnAllZero() {
        val days = listOf(
            day("2026-07-01", 2, 50.0),
            day("2026-07-02", 4, 50.0),
            day("2026-07-03", 3, 50.0)
        )
        val built = ClusteringFeatureBuilder().buildStandardized(days)
        val expenseCol = ClusteringFeatureSchema.FEATURE_NAMES.indexOf("expense_total")
        built.forEach { row ->
            assertEquals(0f, row[expenseCol], 0.0001f)
        }
    }

    @Test
    fun buildStandardized_singleDayAllZeros() {
        val built = ClusteringFeatureBuilder().buildStandardized(listOf(day("2026-07-01", 3, 20.0)))
        assertEquals(1, built.size)
        assertTrue(built.single().all { abs(it) < 0.0001f })
    }
}
