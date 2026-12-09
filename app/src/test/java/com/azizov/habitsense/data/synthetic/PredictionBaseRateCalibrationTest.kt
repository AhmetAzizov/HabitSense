package com.azizov.habitsense.data.synthetic

import com.azizov.habitsense.data.local.entity.HabitEntity
import com.azizov.habitsense.domain.util.DateStringUtils
import java.util.Locale
import kotlin.math.abs
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Checks that every [PredictionAblationScenarios] constant gives the same completion base rate as `full`
 * on the calibration seeds. On failure the message prints the recalibrated `habitCompletionProbability`.
 *
 * The ENRICHED timeline is simulated without Room, mirroring [SyntheticDataGenerator]: `Random(seed)`,
 * default habits with staggered creation dates, then [SyntheticBehaviorEngine] day by day. The base rate is
 * what `HabitPredictionEvaluator` scores: completed / active habit-days from the eval start.
 */
class PredictionBaseRateCalibrationTest {

    private val baseConfig = SyntheticDataConfig(
        startDate = PredictionAblationScenarios.CALIBRATION_START,
        endDate = PredictionAblationScenarios.CALIBRATION_END
    )

    @Test
    fun enrichedAblations_matchFullBaseRate() {
        val target = meanBaseRate(PredictionAblationScenarios.FULL.configure(baseConfig))
        assertTrue("full base rate should be high (got $target)", target in 0.75..0.9)

        val failures = listOf(
            PredictionAblationScenarios.NO_WEEKDAY,
            PredictionAblationScenarios.NO_STREAK,
            PredictionAblationScenarios.NO_MOOD_COMPLETION
        ).mapNotNull { scenario ->
            val achieved = meanBaseRate(scenario.configure(baseConfig))
            if (abs(achieved - target) <= TOLERANCE) {
                null
            } else {
                "${scenario.name}: base rate ${format(achieved)} vs full ${format(target)}; " +
                    "set habitCompletionProbability = ${format(calibrate(scenario, target))}f"
            }
        }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    @Test
    fun independent_probabilityEqualsFullBaseRate() {
        val target = meanBaseRate(PredictionAblationScenarios.FULL.configure(baseConfig))
        val probability = PredictionAblationScenarios.INDEPENDENT.configure(baseConfig).habitCompletionProbability
        assertEquals(
            "independent: set habitCompletionProbability = ${format(target)}f",
            target,
            probability.toDouble(),
            TOLERANCE
        )
    }

    @Test
    fun weekdayScaleZero_zeroesOnlyOffsets_andKeepsRandomStream() {
        // "Other" takes the random-offset branch, so it consumes draws; the habit after it shows that
        // later draws are unchanged when the scale is 0.
        val habits = listOf(
            HabitEntity(id = 1L, name = "Exercise", createdAtDateString = "2026-01-01"),
            HabitEntity(id = 2L, name = "Other", createdAtDateString = "2026-01-01"),
            HabitEntity(id = 3L, name = "Reading", createdAtDateString = "2026-01-01")
        )
        val default = SyntheticBehaviorEngine.buildHabitProfiles(habits, baseConfig, Random(3))
        val scaled = SyntheticBehaviorEngine.buildHabitProfiles(
            habits,
            baseConfig.copy(weekdayEffectScale = 0f),
            Random(3)
        )
        habits.forEach { habit ->
            val d = default.getValue(habit.id)
            val s = scaled.getValue(habit.id)
            assertTrue(d.weekdayLogitOffsets.any { it != 0f })
            assertTrue(s.weekdayLogitOffsets.all { it == 0f })
            assertEquals(d.baseLogit, s.baseLogit, 0f)
            assertEquals(d.moodSensitivity, s.moodSensitivity, 0f)
        }
    }

    /** Bisection on p: with fixed seeds the random stream does not depend on p, and outcomes are monotone in it. */
    private fun calibrate(scenario: PredictionAblationScenario, target: Double): Double {
        val ablated = scenario.ablate(baseConfig)
        var low = 0.01
        var high = 0.99
        repeat(30) {
            val mid = (low + high) / 2
            if (meanBaseRate(ablated.copy(habitCompletionProbability = mid.toFloat())) < target) low = mid else high = mid
        }
        return (low + high) / 2
    }

    private fun meanBaseRate(config: SyntheticDataConfig): Double =
        PredictionAblationScenarios.CALIBRATION_SEEDS.map { seed -> baseRate(config.copy(seed = seed)) }.average()

    private fun baseRate(config: SyntheticDataConfig): Double {
        require(config.profile == SyntheticDataProfile.ENRICHED)
        val random = Random(config.seed)
        val habits = config.defaultHabitNames.mapIndexed { index, name ->
            HabitEntity(
                id = index + 1L,
                name = name,
                createdAtDateString = DateStringUtils.plusDays(
                    config.startDate,
                    index * config.habitCreationStaggerDays.coerceAtLeast(0).toLong()
                )
            )
        }
        val profiles = SyntheticBehaviorEngine.buildHabitProfiles(habits, config, random)
        val engine = SyntheticBehaviorEngine(config, profiles, random)
        var completed = 0
        var active = 0
        DateStringUtils.datesBetweenInclusive(config.startDate, config.endDate).forEach { date ->
            val day = engine.simulateDay(date, habits.filter { it.createdAtDateString <= date })
            if (date >= PredictionAblationScenarios.CALIBRATION_EVAL_START) {
                active += day.habitCompletions.size
                completed += day.habitCompletions.values.count { it }
            }
        }
        return completed.toDouble() / active
    }

    private fun format(value: Double) = String.format(Locale.US, "%.4f", value)

    private companion object {
        const val TOLERANCE = 0.005
    }
}
