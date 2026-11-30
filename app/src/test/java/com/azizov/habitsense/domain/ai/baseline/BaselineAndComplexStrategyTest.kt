package com.azizov.habitsense.domain.ai.baseline

import com.azizov.habitsense.domain.ai.complex.AprioriCorrelationAnalyzer
import com.azizov.habitsense.domain.ai.complex.KMeansDayClusterer
import com.azizov.habitsense.domain.model.DailyData
import com.azizov.habitsense.domain.util.DateStringUtils
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BaselineAndComplexStrategyTest {
    private val habitIds = listOf(1L, 2L)

    private fun day(
        date: String,
        completed: Map<Long, Boolean>,
        mood: Int?,
        expenseTotal: Double,
        activeHabitIds: Set<Long> = completed.keys
    ) = DailyData(
        dateString = date,
        habitCompletionById = completed,
        activeHabitIds = activeHabitIds,
        mood = mood,
        expenseTotal = expenseTotal,
        expenseCount = if (expenseTotal > 0) 1 else 0
    )

    @Test
    fun movingAverage_predictsPerHabitFromTrailingWindow() {
        val history = listOf(
            day("2026-07-01", mapOf(1L to true, 2L to false), 4, 20.0),
            day("2026-07-02", mapOf(1L to true, 2L to true), 3, 10.0),
            day("2026-07-03", mapOf(1L to false, 2L to true), 2, 30.0)
        )

        val insight = MovingAverageHabitPredictor(windowDays = 3).predict(
            history = history,
            targetDateString = "2026-07-04",
            habitIds = habitIds
        )

        val habit1 = insight.predictions.first { it.habitId == 1L }
        val habit2 = insight.predictions.first { it.habitId == 2L }
        assertEquals(2f / 3f, habit1.probabilityComplete, 0.0001f)
        assertEquals(2f / 3f, habit2.probabilityComplete, 0.0001f)
    }

    @Test
    fun movingAverage_ignoresDaysBeforeHabitWasActive() {
        val history = listOf(
            day(
                date = "2026-07-01",
                completed = mapOf(1L to true),
                mood = 4,
                expenseTotal = 20.0,
                activeHabitIds = setOf(1L)
            ),
            day(
                date = "2026-07-02",
                completed = mapOf(1L to false, 2L to true),
                mood = 3,
                expenseTotal = 10.0,
                activeHabitIds = setOf(1L, 2L)
            )
        )

        val insight = MovingAverageHabitPredictor(windowDays = 2).predict(
            history = history,
            targetDateString = "2026-07-03",
            habitIds = habitIds
        )

        val habit2 = insight.predictions.first { it.habitId == 2L }
        assertEquals(1f, habit2.probabilityComplete, 0.0001f)
    }

    @Test
    fun heuristicClusterer_assignsReadableLabels() {
        val data = listOf(
            day("2026-07-01", mapOf(1L to true, 2L to true), 5, 20.0),
            day("2026-07-02", mapOf(1L to false, 2L to false), 2, 200.0)
        )

        val insight = HeuristicDayClusterer().cluster(data, habitIds)
        assertEquals(2, insight.assignments.size)
        assertTrue(insight.assignments.any { it.label == "BalancedDay" })
        assertTrue(insight.assignments.any { it.label == "StressedSpendingDay" })
    }

    @Test
    fun heuristicClusterer_usesOnlyActiveHabitsForCompletionRate() {
        val data = listOf(
            day(
                date = "2026-07-01",
                completed = mapOf(1L to true),
                mood = 5,
                expenseTotal = 20.0,
                activeHabitIds = setOf(1L)
            )
        )

        val insight = HeuristicDayClusterer().cluster(data, habitIds)
        assertEquals("BalancedDay", insight.assignments.first().label)
    }

    @Test
    fun spearman_detectsMonotonicRelationship() {
        val data = (1..10).map { index ->
            day(
                date = "2026-07-${index.toString().padStart(2, '0')}",
                completed = mapOf(1L to true, 2L to false),
                mood = index.coerceAtMost(5),
                expenseTotal = index * 10.0
            )
        }

        val insight = SpearmanCorrelationAnalyzer().analyze(data, habitIds)
        val moodExpense = insight.pairwiseCorrelations.first {
            it.variableA == "mood" && it.variableB == "expense_total"
        }
        assertTrue(moodExpense.coefficient > 0.8f)
        assertNotNull(moodExpense.pValue)
        assertTrue(moodExpense.pValue!! < 0.05)
        insight.pairwiseCorrelations.forEach { pair ->
            pair.pValue?.let { p -> assertTrue(p in 0.0..1.0) }
        }
    }

    @Test
    fun apriori_skipsInactiveHabitsInsteadOfMarkingThemMissed() {
        val data = listOf(
            day(
                date = "2026-07-01",
                completed = mapOf(1L to true),
                mood = 3,
                expenseTotal = 20.0,
                activeHabitIds = setOf(1L)
            ),
            day(
                date = "2026-07-02",
                completed = mapOf(1L to true, 2L to true),
                mood = 4,
                expenseTotal = 30.0,
                activeHabitIds = setOf(1L, 2L)
            )
        )

        val insight = AprioriCorrelationAnalyzer(minSupport = 0f, minConfidence = 0f, minLift = 0f)
            .analyze(data, habitIds)
        val allRuleItems = insight.associationRules.flatMap { it.antecedent + it.consequent }

        assertFalse(allRuleItems.contains("habit_2_miss"))
    }

    @Test
    fun apriori_usesOnlyDaysWhereRuleHabitsWereActive() {
        val data = listOf(
            day("2026-07-01", mapOf(1L to true), 3, 10.0, activeHabitIds = setOf(1L)),
            day("2026-07-02", mapOf(1L to true), 3, 10.0, activeHabitIds = setOf(1L)),
            day("2026-07-03", mapOf(1L to true, 2L to true), 3, 10.0, activeHabitIds = setOf(1L, 2L)),
            day("2026-07-04", mapOf(1L to true, 2L to true), 3, 10.0, activeHabitIds = setOf(1L, 2L))
        )
        val insight = AprioriCorrelationAnalyzer(minSupport = 0f, minConfidence = 0f, minLift = 0f)
            .analyze(data, habitIds)
        val rule = insight.associationRules.first {
            it.antecedent.contains("spend_low") && it.consequent.contains("habit_2_done")
        }
        assertEquals(1.0f, rule.support, 0.0001f)
        assertEquals(1.0f, rule.confidence, 0.0001f)
        assertEquals(2, rule.sampleSize)
    }

    @Test
    fun apriori_skipsSameVariableRules() {
        val data = listOf(
            day("2026-07-01", mapOf(1L to true, 2L to false), 5, 10.0),
            day("2026-07-02", mapOf(1L to false, 2L to true), 2, 200.0),
            day("2026-07-03", mapOf(1L to true, 2L to true), 3, 50.0)
        )
        val insight = AprioriCorrelationAnalyzer(minSupport = 0f, minConfidence = 0f, minLift = 0f)
            .analyze(data, habitIds)
        insight.associationRules.forEach { rule ->
            val antVar = rule.antecedent.first().let { item ->
                when {
                    item.startsWith("habit_") -> item.removeSuffix("_done").removeSuffix("_miss")
                    item.startsWith("mood_") -> "mood"
                    else -> "spend"
                }
            }
            val consVar = rule.consequent.first().let { item ->
                when {
                    item.startsWith("habit_") -> item.removeSuffix("_done").removeSuffix("_miss")
                    item.startsWith("mood_") -> "mood"
                    else -> "spend"
                }
            }
            assertNotEquals(antVar, consVar)
        }
    }

    @Test
    fun apriori_defaultMinLift_keepsOnlyPositiveAssociations() {
        val data = (1..15).map { index ->
            day(
                "2026-07-${index.toString().padStart(2, '0')}",
                mapOf(1L to (index % 2 == 0), 2L to (index % 3 == 0)),
                index.coerceIn(1, 5),
                index * 10.0
            )
        }
        val insight = AprioriCorrelationAnalyzer().analyze(data, habitIds)
        assertTrue(insight.associationRules.all { it.lift >= 1.1f })
    }

    @Test
    fun apriori_spendItemsUseRunMedian() {
        val data = listOf(
            day("2026-07-01", mapOf(1L to true, 2L to true), 3, 0.0),
            day("2026-07-02", mapOf(1L to true, 2L to true), 3, 100.0),
            day("2026-07-03", mapOf(1L to true, 2L to true), 3, 200.0)
        )
        val insight = AprioriCorrelationAnalyzer(minSupport = 0f, minConfidence = 0f, minLift = 0f)
            .analyze(data, habitIds)
        val spendHighRules = insight.associationRules.filter { rule ->
            rule.antecedent.contains("spend_high") || rule.consequent.contains("spend_high")
        }
        assertTrue(spendHighRules.isNotEmpty())
        spendHighRules.filter { it.antecedent.contains("spend_high") }.forEach { rule ->
            assertEquals(1.0f / 3f, rule.support, 0.0001f)
        }
    }

    @Test
    fun heuristic_usesRunMedianSpendThreshold() {
        val data = listOf(
            day("2026-07-01", mapOf(1L to true, 2L to false), 3, 0.0),
            day("2026-07-02", mapOf(1L to true, 2L to false), 3, 100.0),
            day("2026-07-03", mapOf(1L to true, 2L to false), 3, 200.0),
            day("2026-07-04", mapOf(1L to true, 2L to false), 3, 300.0)
        )
        val insight = HeuristicDayClusterer().cluster(data, habitIds)
        val labelsByDate = insight.assignments.associate { it.dateString to it.label }
        assertEquals("MixedDay", labelsByDate["2026-07-01"])
        assertEquals("MixedDay", labelsByDate["2026-07-02"])
        assertEquals("StressedSpendingDay", labelsByDate["2026-07-03"])
        assertEquals("StressedSpendingDay", labelsByDate["2026-07-04"])
    }

    @Test
    fun spearman_usesPairwiseDeletionForMissingMood() {
        val data = (1..10).map { index ->
            day(
                date = "2026-07-${index.toString().padStart(2, '0')}",
                completed = mapOf(1L to true, 2L to false),
                mood = if (index in setOf(2, 5, 8)) null else index.coerceAtMost(5),
                expenseTotal = index * 10.0
            )
        }
        val insight = SpearmanCorrelationAnalyzer().analyze(data, habitIds)
        val moodExpense = insight.pairwiseCorrelations.first {
            it.variableA == "mood" && it.variableB == "expense_total"
        }
        assertEquals(7, moodExpense.sampleSize)
    }

    @Test
    fun spearman_skipsCompletionRateVsHabitPairs() {
        val data = (1..10).map { index ->
            day(
                date = "2026-07-${index.toString().padStart(2, '0')}",
                completed = mapOf(1L to (index % 2 == 0), 2L to (index % 3 == 0)),
                mood = index.coerceAtMost(5),
                expenseTotal = index * 5.0
            )
        }
        val insight = SpearmanCorrelationAnalyzer().analyze(data, habitIds)
        insight.pairwiseCorrelations.forEach { pair ->
            val names = setOf(pair.variableA, pair.variableB)
            assertFalse(
                names.contains("habit_completion_rate") &&
                    (names.contains("habit_1") || names.contains("habit_2"))
            )
        }
    }

    @Test
    fun kMeans_stopsAtConvergence() {
        val groupA = (1..6).map { i ->
            day("2026-06-${i.toString().padStart(2, '0')}", mapOf(1L to true, 2L to true), 5, 5.0)
        }
        val groupB = (1..6).map { i ->
            day("2026-07-${i.toString().padStart(2, '0')}", mapOf(1L to false, 2L to false), 1, 500.0)
        }
        val data = groupA + groupB
        val longRun = KMeansDayClusterer(k = 2, maxIterations = 2000).cluster(data, habitIds)
        val shortRun = KMeansDayClusterer(k = 2, maxIterations = 50).cluster(data, habitIds)
        assertEquals(true, longRun.converged)
        assertTrue(longRun.iterations!! < 10)
        assertEquals(shortRun.assignments.map { it.clusterId }, longRun.assignments.map { it.clusterId })
    }

    @Test
    fun kMeans_isDeterministicForSameSeed() {
        val data = listOf(
            day("2026-07-01", mapOf(1L to true, 2L to true), 5, 10.0),
            day("2026-07-02", mapOf(1L to false, 2L to false), 2, 150.0),
            day("2026-07-03", mapOf(1L to true, 2L to false), 3, 40.0),
            day("2026-07-04", mapOf(1L to false, 2L to true), 4, 80.0)
        )
        val a = KMeansDayClusterer(k = 2).cluster(data, habitIds)
        val b = KMeansDayClusterer(k = 2).cluster(data, habitIds)
        assertEquals(a.assignments.map { it.clusterId }, b.assignments.map { it.clusterId })
    }

    @Test
    fun kMeans_missingMoodDoesNotFormItsOwnCluster() {
        fun groupA(date: String, mood: Int?) = day(date, mapOf(1L to true, 2L to true), mood, 10.0)
        fun groupB(date: String, mood: Int?) = day(date, mapOf(1L to false, 2L to false), mood, 300.0)
        val data = buildList {
            (1..8).forEach { i ->
                val mood = if (i <= 2) null else 5
                add(groupA("2026-06-${i.toString().padStart(2, '0')}", mood))
            }
            (1..8).forEach { i ->
                val mood = if (i <= 2) null else 1
                add(groupB("2026-07-${i.toString().padStart(2, '0')}", mood))
            }
        }
        val insight = KMeansDayClusterer(k = 2).cluster(data, habitIds)
        val groupAIds = (1..8).map { "2026-06-${it.toString().padStart(2, '0')}" }.toSet()
        val groupBIds = (1..8).map { "2026-07-${it.toString().padStart(2, '0')}" }.toSet()
        val byCluster = insight.assignments.groupBy { it.clusterId }
        assertEquals(2, byCluster.size)
        byCluster.values.forEach { members ->
            val dates = members.map { it.dateString }.toSet()
            assertTrue(
                dates.all { it in groupAIds } || dates.all { it in groupBIds }
            )
        }
    }

    @Test
    fun kMeans_duplicateVectorsReduceClusterCount() {
        val data = List(5) { index ->
            day("2026-07-0${index + 1}", mapOf(1L to true, 2L to true), 3, 50.0)
        }
        val insight = KMeansDayClusterer(k = 4).cluster(data, habitIds)
        assertEquals(1, insight.clusterCount)
        assertTrue(insight.assignments.all { it.clusterId == 0 })
        assertEquals(0.0, insight.inertia!!, 1e-6)
    }

    @Test
    fun kMeans_inertiaMatchesAssignedDistances() {
        val data = listOf(
            day("2026-07-01", mapOf(1L to true, 2L to true), 5, 10.0),
            day("2026-07-02", mapOf(1L to false, 2L to false), 2, 150.0),
            day("2026-07-03", mapOf(1L to true, 2L to false), 3, 40.0),
            day("2026-07-04", mapOf(1L to false, 2L to true), 4, 80.0)
        )
        val insight = KMeansDayClusterer(k = 2).cluster(data, habitIds)
        val sumSq = insight.assignments.sumOf { a ->
            val d = a.distanceToCentroid.toDouble()
            d * d
        }
        assertEquals(sumSq, insight.inertia!!, 1e-3)
    }

    @Test
    fun kMeans_everyReportedClusterHasMembers_withManyDuplicateDays() {
        val distinct = listOf(
            Triple(mapOf(1L to true, 2L to true), 5, 0.0),
            Triple(mapOf(1L to false, 2L to false), 1, 0.0),
            Triple(mapOf(1L to true, 2L to false), 3, 120.0),
            Triple(mapOf(1L to false, 2L to true), 2, 300.0),
            Triple(mapOf(1L to true, 2L to true), 4, 40.0)
        )
        val data = (0 until 40).map { index ->
            val (completed, mood, spend) = distinct[index % distinct.size]
            day(DateStringUtils.plusDays("2026-07-01", index.toLong()), completed, mood, spend)
        }
        (1L..100L).forEach { seed ->
            val insight = KMeansDayClusterer(k = 4, seed = seed).cluster(data, habitIds)
            val used = insight.assignments.map { it.clusterId }.toSet()
            assertEquals("seed=$seed", (0 until insight.clusterCount).toSet(), used)
        }
    }

    @Test(expected = IllegalArgumentException::class)
    fun kMeans_rejectsInvalidK() {
        KMeansDayClusterer(k = 0).cluster(emptyList(), habitIds)
    }

    @Test
    fun kMeans_assignsEveryDayToCluster() {
        val data = listOf(
            day("2026-07-01", mapOf(1L to true, 2L to true), 5, 10.0),
            day("2026-07-02", mapOf(1L to false, 2L to false), 2, 150.0),
            day("2026-07-03", mapOf(1L to true, 2L to false), 3, 40.0)
        )

        val insight = KMeansDayClusterer(k = 2).cluster(data, habitIds)
        assertEquals(3, insight.assignments.size)
        assertTrue(insight.assignments.all { it.clusterId in 0..1 })
    }
}
