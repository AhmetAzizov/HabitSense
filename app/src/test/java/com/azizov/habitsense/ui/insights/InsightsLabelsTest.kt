package com.azizov.habitsense.ui.insights

import com.azizov.habitsense.domain.ai.DayTrait
import com.azizov.habitsense.domain.ai.DayTypeProfile
import org.junit.Assert.assertEquals
import org.junit.Test

class InsightsLabelsTest {
    private fun profile(label: String, vararg traits: DayTrait) =
        DayTypeProfile(0, label, 1, null, 0.0, null, traits.toList())

    @Test
    fun heuristicLabelsMapToFixedNames() {
        assertEquals(
            listOf("Balanced days", "Mixed days"),
            dayTypeNames(listOf(profile("BalancedDay"), profile("MixedDay")))
        )
    }

    @Test
    fun kMeansClustersAreNamedFromTraits() {
        val names = dayTypeNames(
            listOf(
                profile("Cluster0", DayTrait.HIGH_MOOD, DayTrait.HIGH_COMPLETION),
                profile("Cluster1", DayTrait.HIGH_SPEND),
                profile("Cluster2")
            )
        )
        assertEquals(listOf("Great days", "Big-spend days", "Typical days"), names)
    }

    @Test
    fun duplicatesGetTraitThenNumber() {
        val names = dayTypeNames(
            listOf(
                profile("Cluster0", DayTrait.HIGH_COMPLETION, DayTrait.LOW_SPEND),
                profile("Cluster1", DayTrait.HIGH_COMPLETION),
                profile("Cluster2"),
                profile("Cluster3")
            )
        )
        assertEquals(
            listOf("Productive days, less spending", "Productive days", "Typical days 1", "Typical days 2"),
            names
        )
    }

    @Test
    fun descriptionJoinsTraits() {
        assertEquals("Close to your average day.", dayTypeDescription(emptyList()))
        assertEquals(
            "Better mood, less spending and more habits done than usual.",
            dayTypeDescription(listOf(DayTrait.HIGH_MOOD, DayTrait.LOW_SPEND, DayTrait.HIGH_COMPLETION))
        )
    }
}
