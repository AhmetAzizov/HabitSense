package com.azizov.habitsense.domain.ai.experiment

interface MemorySampler {
    /** Bytes currently used on the managed heap (total minus free). */
    fun usedHeapBytes(): Long

    /** Bytes allocated on the native heap, or null if the platform cannot report it. */
    fun nativeHeapBytes(): Long?
}

object JvmMemorySampler : MemorySampler {
    override fun usedHeapBytes(): Long =
        Runtime.getRuntime().let { it.totalMemory() - it.freeMemory() }

    override fun nativeHeapBytes(): Long? = null
}
