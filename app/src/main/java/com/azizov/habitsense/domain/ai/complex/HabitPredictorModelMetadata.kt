package com.azizov.habitsense.domain.ai.complex

import com.azizov.habitsense.domain.model.HabitPredictionFeatureSchema

data class HabitPredictorModelMetadata(
    val featureSchemaVersion: Int,
    val featureDimension: Int,
    val minHistoryDays: Int,
    val decisionThreshold: Float
) {
    /** null when the model matches the app's HabitPredictionFeatureSchema; otherwise a human-readable reason. */
    fun incompatibilityReason(): String? = when {
        featureSchemaVersion != HabitPredictionFeatureSchema.VERSION ->
            "featureSchemaVersion $featureSchemaVersion != ${HabitPredictionFeatureSchema.VERSION}"
        featureDimension != HabitPredictionFeatureSchema.DIMENSION ->
            "featureDimension $featureDimension != ${HabitPredictionFeatureSchema.DIMENSION}"
        minHistoryDays != HabitPredictionFeatureSchema.MIN_HISTORY_DAYS ->
            "minHistoryDays $minHistoryDays != ${HabitPredictionFeatureSchema.MIN_HISTORY_DAYS}"
        !decisionThreshold.isFinite() || decisionThreshold <= 0f || decisionThreshold >= 1f ->
            "decisionThreshold $decisionThreshold not in (0, 1)"
        else -> null
    }
}
