package com.azizov.habitsense.domain.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StatisticsTest {
    @Test
    fun normalCdf_zeroIsHalf() {
        assertEquals(0.5, Statistics.normalCdf(0.0), 1e-7)
    }

    @Test
    fun normalCdf_standardTail() {
        assertEquals(0.9750, Statistics.normalCdf(1.96), 1e-4)
        assertEquals(0.0250, Statistics.normalCdf(-1.96), 1e-4)
    }

    @Test
    fun spearmanPValue_knownCases() {
        assertEquals(0.0077, Statistics.spearmanPValue(0.5, 28)!!, 1e-3)
        assertEquals(1.0, Statistics.spearmanPValue(0.0, 50)!!, 1e-9)
        assertEquals(
            Statistics.spearmanPValue(0.5, 28),
            Statistics.spearmanPValue(-0.5, 28)
        )
        assertNull(Statistics.spearmanPValue(0.3, 3))
        assertEquals(0.0, Statistics.spearmanPValue(1.0, 20)!!, 1e-9)
    }
}
