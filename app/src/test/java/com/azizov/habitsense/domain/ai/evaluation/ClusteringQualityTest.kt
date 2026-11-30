package com.azizov.habitsense.domain.ai.evaluation

import com.azizov.habitsense.domain.ai.model.DayClusterAssignment
import com.azizov.habitsense.domain.ai.model.DayClusterInsight
import com.azizov.habitsense.domain.model.DailyData
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ClusteringQualityTest {
    private fun vec(vararg v: Float) = v.toList().toFloatArray()

    @Test
    fun silhouette_twoTightGroupsHighScore() {
        val vectors = List(3) { vec(0f, 0f, 0f, 0f) } + List(3) { vec(10f, 10f, 10f, 10f) }
        val ids = intArrayOf(0, 0, 0, 1, 1, 1)
        val score = ClusteringQuality.silhouette(vectors, ids)
        assertTrue(score != null && score > 0.9)
    }

    @Test
    fun silhouette_singleClusterNull() {
        val vectors = List(5) { vec(1f, 2f, 3f, 4f) }
        val ids = IntArray(5)
        assertNull(ClusteringQuality.silhouette(vectors, ids))
    }

    @Test
    fun silhouette_threePointsSingletonContributesZero() {
        val vectors = listOf(vec(0f, 0f), vec(0.1f, 0f), vec(10f, 10f))
        val ids = intArrayOf(0, 0, 1)
        val score = ClusteringQuality.silhouette(vectors, ids)
        // Singleton (index 2) scores 0; the other two points share a tight cluster ~0.993 each.
        assertEquals(0.6619408070326775, score!!, 1e-9)
    }

    @Test
    fun evaluate_mismatchedDatesThrows() {
        val data = listOf(day("2026-01-01"), day("2026-01-02"))
        val insight = DayClusterInsight(
            assignments = listOf(
                DayClusterAssignment("2026-01-01", 0, "A", 0f),
                DayClusterAssignment("2026-01-03", 0, "A", 0f)
            ),
            clusterCount = 1,
            strategyName = "test",
            strategyVersion = "1"
        )
        try {
            ClusteringQuality.evaluate(insight, data)
            error("expected IllegalArgumentException")
        } catch (e: IllegalArgumentException) {
            // expected
        }
    }

    @Test
    fun evaluate_labelSharesAndLargestShare() {
        val data = listOf(day("2026-01-01"), day("2026-01-02"), day("2026-01-03"))
        val insight = DayClusterInsight(
            assignments = listOf(
                DayClusterAssignment("2026-01-01", 0, "A", 0f),
                DayClusterAssignment("2026-01-02", 0, "A", 0f),
                DayClusterAssignment("2026-01-03", 1, "B", 0f)
            ),
            clusterCount = 2,
            strategyName = "test",
            strategyVersion = "1"
        )
        val result = ClusteringQuality.evaluate(insight, data)
        assertEquals(1.0, result.labelShares.values.sum(), 1e-9)
        assertEquals(2.0 / 3.0, result.largestLabelShare, 1e-9)
    }

    @Test
    fun toQualityMetrics_omitsNullSilhouette() {
        val result = ClusteringQualityResult(
            dayCount = 1,
            clusterCount = 1,
            silhouette = null,
            labelShares = mapOf("A" to 1.0),
            largestLabelShare = 1.0
        )
        assertTrue(!result.toQualityMetrics().containsKey("silhouette"))
    }

    private fun day(date: String) = DailyData(
        dateString = date,
        habitCompletionById = emptyMap(),
        activeHabitIds = emptySet(),
        mood = 3,
        expenseTotal = 10.0,
        expenseCount = 1
    )
}
