package com.azizov.habitsense.domain.ai.complex

import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class HabitPredictorModelMetadataTest {
    @Test
    fun compatibleMetadata_returnsNull() {
        val meta = HabitPredictorModelMetadata(2, 49, 7, 0.6f)
        assertNull(meta.incompatibilityReason())
    }

    @Test
    fun incompatibleVersion() {
        assertNotNull(HabitPredictorModelMetadata(1, 49, 7, 0.5f).incompatibilityReason())
    }

    @Test
    fun incompatibleDimension() {
        assertNotNull(HabitPredictorModelMetadata(2, 42, 7, 0.5f).incompatibilityReason())
    }

    @Test
    fun incompatibleMinHistory() {
        assertNotNull(HabitPredictorModelMetadata(2, 49, 6, 0.5f).incompatibilityReason())
    }

    @Test
    fun invalidThresholds() {
        listOf(0f, 1f, -0.1f, Float.NaN).forEach { threshold ->
            assertNotNull(
                HabitPredictorModelMetadata(2, 49, 7, threshold).incompatibilityReason()
            )
        }
    }
}
