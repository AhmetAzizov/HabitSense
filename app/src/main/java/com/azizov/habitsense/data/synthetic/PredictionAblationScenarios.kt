package com.azizov.habitsense.data.synthetic

data class PredictionAblationScenario(
    val name: String,
    val ablate: (SyntheticDataConfig) -> SyntheticDataConfig,
    val habitCompletionProbability: Float? = null
) {
    fun configure(base: SyntheticDataConfig): SyntheticDataConfig {
        val ablated = ablate(base)
        return habitCompletionProbability?.let { ablated.copy(habitCompletionProbability = it) } ?: ablated
    }
}

// Each scenario turns off one planted effect, independent turns off all of them.
// The probabilities are calibrated on seeds 1-20 to keep the completion rate of full.
// If the generator changes, PredictionBaseRateCalibrationTest prints the new values.
object PredictionAblationScenarios {
    val CALIBRATION_SEEDS = 1L..20L
    const val CALIBRATION_START = "2026-01-01"
    const val CALIBRATION_END = "2026-12-31"
    const val CALIBRATION_EVAL_START = "2026-01-08"

    val FULL = PredictionAblationScenario(name = "full", ablate = { it })

    val NO_WEEKDAY = PredictionAblationScenario(
        name = "no-weekday",
        ablate = { it.copy(weekdayEffectScale = 0f) },
        // 0.65 already matches full, the weekday offsets mostly cancel out
        habitCompletionProbability = 0.65f
    )

    val NO_STREAK = PredictionAblationScenario(
        name = "no-streak",
        ablate = { it.copy(streakBonusPerDay = 0f) },
        habitCompletionProbability = 0.8132f
    )

    val NO_MOOD_COMPLETION = PredictionAblationScenario(
        name = "no-mood-completion",
        ablate = { it.copy(moodLinkedCompletionStrength = 0f) },
        habitCompletionProbability = 0.6446f
    )

    val INDEPENDENT = PredictionAblationScenario(
        name = "independent",
        ablate = { it.copy(profile = SyntheticDataProfile.INDEPENDENT) },
        habitCompletionProbability = 0.8170f
    )

    val all = listOf(FULL, NO_WEEKDAY, NO_STREAK, NO_MOOD_COMPLETION, INDEPENDENT)
}
