package com.azizov.habitsense.data.platform

import android.os.Debug
import com.azizov.habitsense.domain.ai.experiment.JvmMemorySampler
import com.azizov.habitsense.domain.ai.experiment.MemorySampler

object AndroidMemorySampler : MemorySampler {
    override fun usedHeapBytes(): Long = JvmMemorySampler.usedHeapBytes()

    override fun nativeHeapBytes(): Long = Debug.getNativeHeapAllocatedSize()
}