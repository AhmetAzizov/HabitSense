package com.azizov.habitsense.domain.ai.evaluation

import com.azizov.habitsense.domain.ai.model.AssociationRule
import com.azizov.habitsense.domain.ai.model.CorrelationInsight
import com.azizov.habitsense.domain.ai.model.CorrelationPair
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlantedEffectEvaluatorTest {
    private val habitIds = listOf(1L, 2L)

    private fun spearmanInsight(pairs: List<CorrelationPair>) = CorrelationInsight(
        pairwiseCorrelations = pairs,
        strategyName = "SpearmanRank",
        strategyVersion = "2.1"
    )

    private fun aprioriInsight(rules: List<AssociationRule>) = CorrelationInsight(
        pairwiseCorrelations = emptyList(),
        associationRules = rules,
        strategyName = "AprioriRuleMining",
        strategyVersion = "2.0"
    )

    private fun pair(a: String, b: String, coef: Float, p: Double?) = CorrelationPair(a, b, coef, "Weak", 10, p)

    @Test
    fun spearman_moodCompletionDetected() {
        val scores = PlantedEffectEvaluator.scoreSpearman(
            spearmanInsight(listOf(pair("mood", "habit_1", 0.3f, 0.01))),
            habitIds
        )
        assertTrue(scores.getValue(PlantedEffect.MOOD_COMPLETION).detectedByTarget["habit_1"]!!)
    }

    @Test
    fun spearman_moodCompletionNotDetectedHighPOrNegative() {
        val highP = PlantedEffectEvaluator.scoreSpearman(
            spearmanInsight(listOf(pair("mood", "habit_1", 0.3f, 0.2))),
            habitIds
        )
        assertFalse(highP.getValue(PlantedEffect.MOOD_COMPLETION).detectedByTarget["habit_1"]!!)

        val negative = PlantedEffectEvaluator.scoreSpearman(
            spearmanInsight(listOf(pair("mood", "habit_1", -0.3f, 0.01))),
            habitIds
        )
        assertFalse(negative.getValue(PlantedEffect.MOOD_COMPLETION).detectedByTarget["habit_1"]!!)
    }

    @Test
    fun spearman_partialDetectionMetrics() {
        val scores = PlantedEffectEvaluator.scoreSpearman(
            spearmanInsight(listOf(pair("mood", "habit_1", 0.3f, 0.01))),
            habitIds
        )
        val metrics = scores.toQualityMetrics()
        assertEquals(1.0, metrics["moodCompletionDetected"]!!, 1e-9)
        assertEquals(2.0, metrics["moodCompletionPlanted"]!!, 1e-9)
    }

    @Test
    fun spearman_swappedPairOrderDetected() {
        val scores = PlantedEffectEvaluator.scoreSpearman(
            spearmanInsight(listOf(pair("habit_1", "mood", 0.3f, 0.01))),
            habitIds
        )
        assertTrue(scores.getValue(PlantedEffect.MOOD_COMPLETION).detectedByTarget["habit_1"]!!)
    }

    @Test
    fun spearman_lowMoodSpendDetected() {
        val scores = PlantedEffectEvaluator.scoreSpearman(
            spearmanInsight(listOf(pair("mood", "expense_total", -0.2f, 0.001))),
            habitIds
        )
        assertEquals(1.0, scores.toQualityMetrics()["lowMoodSpendDetected"]!!, 1e-9)
    }

    @Test
    fun spearman_nullPValueNotDetected() {
        val scores = PlantedEffectEvaluator.scoreSpearman(
            spearmanInsight(listOf(pair("mood", "habit_1", 0.3f, null))),
            habitIds
        )
        assertFalse(scores.getValue(PlantedEffect.MOOD_COMPLETION).detectedByTarget["habit_1"]!!)
    }

    private fun rule(ante: String, cons: String) = AssociationRule(
        antecedent = listOf(ante),
        consequent = listOf(cons),
        support = 0.2f,
        confidence = 0.7f,
        lift = 1.2f
    )

    @Test
    fun apriori_moodCompletionBothDirections() {
        val forward = PlantedEffectEvaluator.scoreApriori(
            aprioriInsight(listOf(rule("mood_high", "habit_1_done"))),
            habitIds
        )
        assertTrue(forward.getValue(PlantedEffect.MOOD_COMPLETION).detectedByTarget["habit_1"]!!)

        val reverse = PlantedEffectEvaluator.scoreApriori(
            aprioriInsight(listOf(rule("habit_1_done", "mood_high"))),
            habitIds
        )
        assertTrue(reverse.getValue(PlantedEffect.MOOD_COMPLETION).detectedByTarget["habit_1"]!!)
    }

    @Test
    fun apriori_wrongRuleNotDetected() {
        val scores = PlantedEffectEvaluator.scoreApriori(
            aprioriInsight(listOf(rule("mood_high", "habit_1_miss"))),
            habitIds
        )
        assertFalse(scores.getValue(PlantedEffect.MOOD_COMPLETION).detectedByTarget["habit_1"]!!)
    }

    @Test
    fun apriori_lowMoodSpendDetected() {
        val scores = PlantedEffectEvaluator.scoreApriori(
            aprioriInsight(listOf(rule("spend_high", "mood_low"))),
            habitIds
        )
        assertEquals(1.0, scores.toQualityMetrics()["lowMoodSpendDetected"]!!, 1e-9)
    }

    @Test
    fun apriori_emptyRulesDetectNothing() {
        val metrics = PlantedEffectEvaluator.scoreApriori(aprioriInsight(emptyList()), habitIds).toQualityMetrics()
        assertEquals(0.0, metrics["moodCompletionDetected"]!!, 1e-9)
        assertEquals(0.0, metrics["lowMoodSpendDetected"]!!, 1e-9)
    }
}
