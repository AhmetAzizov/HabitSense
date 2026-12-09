package com.azizov.habitsense.data.synthetic

/**
 * One habit-prediction evaluation scenario: [ablate] switches planted effects off, then
 * [habitCompletionProbability] (when set) restores the completion base rate of [PredictionAblationScenarios.FULL].
 */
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

/**
 * Planted-effect ablations for `PredictionEvaluationInstrumentedTest`.
 *
 * `full` is the default ENRICHED config (it reproduces the documented results). Each other scenario removes
 * one effect (or all of them, `independent`) and is base-rate matched to `full`: its
 * `habitCompletionProbability` was calibrated on [CALIBRATION_SEEDS] (training seeds, never the evaluation
 * seeds 101–110), 2026 calendar, active habit-days from [CALIBRATION_EVAL_START].
 * `PredictionBaseRateCalibrationTest` (JVM) checks every constant to ±0.005 and prints a new value if a
 * generator change breaks it.
 */
object PredictionAblationScenarios {
    val CALIBRATION_SEEDS = 1L..20L
    const val CALIBRATION_START = "2026-01-01"
    const val CALIBRATION_END = "2026-12-31"
    const val CALIBRATION_EVAL_START = "2026-01-08"

    val FULL = PredictionAblationScenario(name = "full", ablate = { it })

    val NO_WEEKDAY = PredictionAblationScenario(
        name = "no-weekday",
        ablate = { it.copy(weekdayEffectScale = 0f) },
        // The default 0.65 already matches `full` within ±0.005 (weekday offsets roughly cancel out).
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

    /** i.i.d. completion: the expected base rate equals `habitCompletionProbability`. */
    val INDEPENDENT = PredictionAblationScenario(
        name = "independent",
        ablate = { it.copy(profile = SyntheticDataProfile.INDEPENDENT) },
        habitCompletionProbability = 0.8170f
    )

    val all = listOf(FULL, NO_WEEKDAY, NO_STREAK, NO_MOOD_COMPLETION, INDEPENDENT)
}
