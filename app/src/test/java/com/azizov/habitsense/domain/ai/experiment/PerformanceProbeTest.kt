package com.azizov.habitsense.domain.ai.experiment

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PerformanceProbeTest {
    @Test
    fun usedHeapDelta_matchesByteDifferenceInKb() {
        val sampler = QueuedMemorySampler(
            used = listOf(1_000_000L, 1_000_000L + 2048L * 1024),
            native = listOf(null, null)
        )
        val probe = PerformanceProbe(sampler)
        val (_, metrics) = probe.measure { "ok" }
        assertEquals(2048L, metrics.usedHeapDeltaKb)
    }

    @Test
    fun usedHeapDelta_canBeNegative() {
        val sampler = QueuedMemorySampler(
            used = listOf(3_048_576L, 1_000_000L),
            native = listOf(null, null)
        )
        val probe = PerformanceProbe(sampler)
        val (_, metrics) = probe.measure { "ok" }
        assertTrue(metrics.usedHeapDeltaKb < 0)
    }

    @Test
    fun nativeDelta_nullWhenEitherReadingNull() {
        val sampler = QueuedMemorySampler(
            used = listOf(0L, 0L),
            native = listOf(null, 1024L)
        )
        val probe = PerformanceProbe(sampler)
        val (_, metrics) = probe.measure { "ok" }
        assertNull(metrics.nativeHeapDeltaKb)
    }

    @Test
    fun nativeDelta_computesKbDifference() {
        val sampler = QueuedMemorySampler(
            used = listOf(0L, 0L),
            native = listOf(1024L, 3_072L)
        )
        val probe = PerformanceProbe(sampler)
        val (_, metrics) = probe.measure { "ok" }
        assertEquals(2L, metrics.nativeHeapDeltaKb)
    }

    @Test
    fun executionTimeNs_atLeastSleepDuration() {
        val sampler = QueuedMemorySampler(used = listOf(0L, 0L), native = listOf(null, null))
        val probe = PerformanceProbe(sampler)
        val (_, metrics) = probe.measure {
            Thread.sleep(5)
        }
        assertTrue(metrics.executionTimeNs >= 5_000_000)
    }

    @Test(expected = IllegalStateException::class)
    fun throwingBlock_propagates() {
        val sampler = QueuedMemorySampler(used = listOf(0L, 0L), native = listOf(null, null))
        PerformanceProbe(sampler).measure<Unit> { throw IllegalStateException("fail") }
    }

    private class QueuedMemorySampler(
        private val used: List<Long>,
        private val native: List<Long?>
    ) : MemorySampler {
        private var index = 0

        override fun usedHeapBytes(): Long = used[index++]

        override fun nativeHeapBytes(): Long? = native[index - 1]
    }
}
