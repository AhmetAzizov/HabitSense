package com.azizov.habitsense.domain.ai.evaluation

import com.azizov.habitsense.domain.ai.model.AssociationRule
import com.azizov.habitsense.domain.ai.model.CorrelationInsight
import com.azizov.habitsense.domain.ai.model.CorrelationPair

enum class PlantedEffect { MOOD_COMPLETION, LOW_MOOD_SPEND }

data class EffectDetectionResult(
    val effect: PlantedEffect,
    /** One entry per planted pair: "habit_<id>" for MOOD_COMPLETION, "expense_total" for LOW_MOOD_SPEND. */
    val detectedByTarget: Map<String, Boolean>
) {
    val plantedCount: Int get() = detectedByTarget.size
    val detectedCount: Int get() = detectedByTarget.count { it.value }
}

object PlantedEffectEvaluator {
    const val ALPHA = 0.05

    fun scoreSpearman(insight: CorrelationInsight, habitIds: List<Long>): Map<PlantedEffect, EffectDetectionResult> {
        val pairs = insight.pairwiseCorrelations
        val moodCompletion = habitIds.associate { habitId ->
            val target = "habit_$habitId"
            val detected = findPair(pairs, "mood", target)?.let { pair ->
                pair.coefficient > 0f &&
                    pair.pValue != null &&
                    pair.pValue < ALPHA
            } == true
            target to detected
        }
        val lowMoodSpend = mapOf(
            "expense_total" to (
                findPair(pairs, "mood", "expense_total")?.let { pair ->
                    pair.coefficient < 0f &&
                        pair.pValue != null &&
                        pair.pValue < ALPHA
                } == true
                )
        )
        return mapOf(
            PlantedEffect.MOOD_COMPLETION to EffectDetectionResult(PlantedEffect.MOOD_COMPLETION, moodCompletion),
            PlantedEffect.LOW_MOOD_SPEND to EffectDetectionResult(PlantedEffect.LOW_MOOD_SPEND, lowMoodSpend)
        )
    }

    fun scoreApriori(insight: CorrelationInsight, habitIds: List<Long>): Map<PlantedEffect, EffectDetectionResult> {
        val rules = insight.associationRules
        val moodCompletion = habitIds.associate { habitId ->
            val target = "habit_$habitId"
            val expectedSets = listOf(
                setOf("mood_high", "habit_${habitId}_done"),
                setOf("mood_low", "habit_${habitId}_miss")
            )
            val detected = expectedSets.any { expected ->
                rules.any { rule -> ruleMatches(rule, expected) }
            }
            target to detected
        }
        val lowMoodSpend = mapOf(
            "expense_total" to rules.any { rule ->
                ruleMatches(rule, setOf("mood_low", "spend_high")) ||
                    ruleMatches(rule, setOf("mood_high", "spend_low"))
            }
        )
        return mapOf(
            PlantedEffect.MOOD_COMPLETION to EffectDetectionResult(PlantedEffect.MOOD_COMPLETION, moodCompletion),
            PlantedEffect.LOW_MOOD_SPEND to EffectDetectionResult(PlantedEffect.LOW_MOOD_SPEND, lowMoodSpend)
        )
    }

    private fun findPair(pairs: List<CorrelationPair>, a: String, b: String): CorrelationPair? =
        pairs.find { (it.variableA == a && it.variableB == b) || (it.variableA == b && it.variableB == a) }

    private fun ruleMatches(rule: AssociationRule, expected: Set<String>): Boolean {
        if (rule.antecedent.size != 1 || rule.consequent.size != 1) return false
        val items = setOf(rule.antecedent.first(), rule.consequent.first())
        return items == expected
    }
}

fun Map<PlantedEffect, EffectDetectionResult>.toQualityMetrics(): Map<String, Double> {
    val mood = getValue(PlantedEffect.MOOD_COMPLETION)
    val spend = getValue(PlantedEffect.LOW_MOOD_SPEND)
    return mapOf(
        "moodCompletionDetected" to mood.detectedCount.toDouble(),
        "moodCompletionPlanted" to mood.plantedCount.toDouble(),
        "lowMoodSpendDetected" to if (spend.detectedByTarget.values.any { it }) 1.0 else 0.0,
        "lowMoodSpendPlanted" to 1.0
    )
}
