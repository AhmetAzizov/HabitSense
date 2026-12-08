package com.azizov.habitsense.domain.ai

import com.azizov.habitsense.domain.ai.model.DayClusterAssignment
import com.azizov.habitsense.domain.ai.model.DayClusterInsight
import com.azizov.habitsense.domain.model.DailyData
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DayTypeSummarizerTest {
    private fun day(date: String, mood: Int?, spend: Double, done: Boolean?) = DailyData(
        dateString = date,
        habitCompletionById = if (done == null) emptyMap() else mapOf(1L to done),
        activeHabitIds = if (done == null) emptySet() else setOf(1L),
        mood = mood,
        expenseTotal = spend,
        expenseCount = if (spend > 0) 1 else 0
    )

    private fun insight(vararg clusterIds: Int) = DayClusterInsight(
        assignments = clusterIds.mapIndexed { i, id ->
            DayClusterAssignment("2026-01-%02d".format(i + 1), id, "Cluster$id", 0f)
        },
        clusterCount = clusterIds.distinct().size,
        strategyName = "KMeans",
        strategyVersion = "2.0"
    )

    @Test
    fun profilesUseRawAveragesAndTraits() {
        val days = listOf(
            day("2026-01-01", 5, 0.0, true),
            day("2026-01-02", 5, 0.0, true),
            day("2026-01-03", 1, 50.0, false),
            day("2026-01-04", null, 30.0, null)
        )
        val profiles = DayTypeSummarizer.summarize(insight(0, 0, 1, 1), days)

        assertEquals(2, profiles.size)
        val good = profiles.first { it.clusterId == 0 }
        assertEquals(5f, good.averageMood!!, 0.001f)
        assertEquals(1f, good.averageCompletion!!, 0.001f)
        assertEquals(0.0, good.averageSpend, 0.001)
        assertTrue(DayTrait.HIGH_MOOD in good.traits)
        assertTrue(DayTrait.HIGH_COMPLETION in good.traits)
        assertTrue(DayTrait.LOW_SPEND in good.traits)

        val bad = profiles.first { it.clusterId == 1 }
        // Day 4 has no mood and no active habit: excluded from those means, counted in spend.
        assertEquals(1f, bad.averageMood!!, 0.001f)
        assertEquals(0f, bad.averageCompletion!!, 0.001f)
        assertEquals(40.0, bad.averageSpend, 0.001)
        assertTrue(DayTrait.LOW_MOOD in bad.traits)
        assertTrue(DayTrait.HIGH_SPEND in bad.traits)
    }

    @Test
    fun constantFeatureGivesNoTraitAndMissingGivesNull() {
        val days = listOf(day("2026-01-01", null, 10.0, null), day("2026-01-02", null, 10.0, null))
        val profile = DayTypeSummarizer.summarize(insight(0, 0), days).single()
        assertNull(profile.averageMood)
        assertNull(profile.averageCompletion)
        assertTrue(profile.traits.isEmpty())
    }

    @Test
    fun sortedByDayCount() {
        val days = (1..3).map { day("2026-01-%02d".format(it), 3, 0.0, true) }
        val profiles = DayTypeSummarizer.summarize(insight(2, 0, 0), days)
        assertEquals(listOf(0, 2), profiles.map { it.clusterId })
    }
}
