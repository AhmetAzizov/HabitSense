package com.azizov.habitsense.domain.ai

import com.azizov.habitsense.domain.model.DailyData
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SpendThresholdTest {
    private fun day(expenseTotal: Double) = DailyData(
        dateString = "2026-01-01",
        habitCompletionById = emptyMap(),
        activeHabitIds = emptySet(),
        mood = null,
        expenseTotal = expenseTotal,
        expenseCount = if (expenseTotal > 0) 1 else 0
    )

    @Test
    fun emptyListGivesZero() {
        assertEquals(0.0, SpendThreshold.highSpendThreshold(emptyList()), 0.0)
    }

    @Test
    fun oddCountMedian() {
        val data = listOf(day(0.0), day(100.0), day(200.0))
        assertEquals(100.0, SpendThreshold.highSpendThreshold(data), 0.0)
    }

    @Test
    fun evenCountMedian() {
        val data = listOf(day(0.0), day(100.0), day(200.0), day(300.0))
        assertEquals(150.0, SpendThreshold.highSpendThreshold(data), 0.0)
    }

    @Test
    fun sparseSpenderFallsBackToMedianOfSpendDays() {
        val data = listOf(day(0.0), day(0.0), day(0.0), day(20.0), day(80.0))
        val threshold = SpendThreshold.highSpendThreshold(data)
        assertEquals(50.0, threshold, 0.0)
        assertFalse(SpendThreshold.isHighSpend(day(20.0), threshold))
        assertTrue(SpendThreshold.isHighSpend(day(80.0), threshold))
    }

    @Test
    fun noSpendDaysGivesZero() {
        assertEquals(0.0, SpendThreshold.highSpendThreshold(listOf(day(0.0), day(0.0))), 0.0)
    }

    @Test
    fun isHighSpendIsStrict() {
        val d = day(100.0)
        val threshold = 100.0
        assertFalse(SpendThreshold.isHighSpend(d, threshold))
        assertTrue(SpendThreshold.isHighSpend(d.copy(expenseTotal = threshold + 0.01), threshold))
    }
}
