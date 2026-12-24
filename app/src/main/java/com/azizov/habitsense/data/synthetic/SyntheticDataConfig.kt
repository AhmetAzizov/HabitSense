package com.azizov.habitsense.data.synthetic

data class SyntheticDataConfig(
    val seed: Long = 42L,
    val startDate: String,
    val endDate: String,
    val defaultHabitNames: List<String> = listOf("Exercise", "Reading", "Meditation", "Sleep Early"),
    val habitCompletionProbability: Float = 0.65f,
    val moodLogProbability: Float = 0.85f,
    val expenseDayProbability: Float = 0.75f,
    val maxExpensesPerDay: Int = 4,
    val minExpenseAmount: Double = 5.0,
    val maxExpenseAmount: Double = 250.0,
    val clearExistingData: Boolean = true,
    val profile: SyntheticDataProfile = SyntheticDataProfile.ENRICHED,
    // Lag-1 autocorrelation of mood, AR(1)
    val moodPersistence: Float = 0.65f,
    val moodMean: Float = 3f,
    // Long-run SD, does not depend on moodPersistence
    val moodStdDev: Float = 1.1f,
    // Logit shift for a full 2-point mood move (3 to 5 or 3 to 1), then scaled per habit by 0.75 to 1.25
    val moodLinkedCompletionStrength: Float = 0.45f,
    val streakBonusPerDay: Float = 0.32f,
    val maxStreakBonusDays: Int = 5,
    // Multiplies the weekday offsets, 0 turns them off. Random draws stay the same, so 1 keeps old seeds unchanged.
    val weekdayEffectScale: Float = 1f,
    val expenseLowMoodBoost: Float = 1.35f,
    val habitCreationStaggerDays: Int = 14
)