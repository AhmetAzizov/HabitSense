package com.azizov.habitsense.domain.ai.experiment

import com.azizov.habitsense.domain.ai.model.PerformanceMetrics

class PerformanceProbe(private val memorySampler: MemorySampler = JvmMemorySampler) {
    fun <T> measure(block: () -> T): Pair<T, PerformanceMetrics> {
        Runtime.getRuntime().gc()
        val beforeUsed = memorySampler.usedHeapBytes()
        val beforeNative = memorySampler.nativeHeapBytes()
        val startNs = System.nanoTime()

        val result = block()

        val endNs = System.nanoTime()
        val afterUsed = memorySampler.usedHeapBytes()
        val afterNative = memorySampler.nativeHeapBytes()

        val usedHeapDeltaKb = (afterUsed - beforeUsed) / 1024
        val nativeHeapDeltaKb = when {
            beforeNative == null || afterNative == null -> null
            else -> (afterNative - beforeNative) / 1024
        }

        return result to PerformanceMetrics(
            executionTimeNs = endNs - startNs,
            usedHeapDeltaKb = usedHeapDeltaKb,
            nativeHeapDeltaKb = nativeHeapDeltaKb
        )
    }
}
