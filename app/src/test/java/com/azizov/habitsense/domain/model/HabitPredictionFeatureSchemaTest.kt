package com.azizov.habitsense.domain.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HabitPredictionFeatureSchemaTest {
    @Test
    fun versionDimensionAndMinHistory() {
        assertEquals(2, HabitPredictionFeatureSchema.VERSION)
        assertEquals(49, HabitPredictionFeatureSchema.DIMENSION)
        assertEquals(42, HabitPredictionFeatureSchema.HISTORY_DIMENSION)
        assertEquals(HabitPredictionFeatureSchema.WINDOW_DAYS, HabitPredictionFeatureSchema.MIN_HISTORY_DAYS)
    }

    @Test
    fun featureNames_has49DistinctEndsWithTargetWeekdayNames() {
        val names = HabitPredictionFeatureSchema.featureNames()
        assertEquals(49, names.size)
        assertEquals(names.size, names.distinct().size)
        assertEquals(HabitPredictionFeatureSchema.TARGET_FEATURE_NAMES, names.takeLast(7))
    }
}
