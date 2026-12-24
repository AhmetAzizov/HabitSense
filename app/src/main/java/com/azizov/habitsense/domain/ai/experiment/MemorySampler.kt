package com.azizov.habitsense.domain.ai.experiment

interface MemorySampler {
    fun usedHeapBytes(): Long

    fun nativeHeapBytes(): Long?
}

object JvmMemorySampler : MemorySampler {
    override fun usedHeapBytes(): Long =
        Runtime.getRuntime().let { it.totalMemory() - it.freeMemory() }

    override fun nativeHeapBytes(): Long? = null
}
