package com.azizov.habitsense.ui.insights

import com.azizov.habitsense.domain.ai.DayTrait
import com.azizov.habitsense.domain.ai.DayTypeProfile
import com.azizov.habitsense.domain.util.DateStringUtils

internal fun variableLabel(variable: String, habitNames: Map<Long, String>): String =
    when (variable) {
        "mood" -> "Mood"
        "expense_total" -> "Daily spend"
        "expense_count" -> "Purchases"
        "habit_completion_rate" -> "Habit completion"
        else -> {
            if (variable.startsWith("habit_")) {
                val id = variable.removePrefix("habit_").toLongOrNull()
                if (id != null) {
                    habitNames[id] ?: "Habit #$id"
                } else {
                    variable
                }
            } else {
                variable
            }
        }
    }

internal fun itemLabel(item: String, habitNames: Map<Long, String>): String =
    when (item) {
        "mood_high" -> "High mood"
        "mood_mid" -> "Medium mood"
        "mood_low" -> "Low mood"
        "spend_high" -> "High spend"
        "spend_low" -> "Low spend"
        else -> {
            when {
                item.endsWith("_done") && item.startsWith("habit_") -> {
                    val idPart = item.removeSuffix("_done").removePrefix("habit_")
                    val id = idPart.toLongOrNull()
                    val name = id?.let { habitNames[it] } ?: "Habit #$idPart"
                    "$name done"
                }
                item.endsWith("_miss") && item.startsWith("habit_") -> {
                    val idPart = item.removeSuffix("_miss").removePrefix("habit_")
                    val id = idPart.toLongOrNull()
                    val name = id?.let { habitNames[it] } ?: "Habit #$idPart"
                    "$name missed"
                }
                else -> item
            }
        }
    }

private fun traitPhrase(trait: DayTrait): String = when (trait) {
    DayTrait.HIGH_MOOD -> "better mood"
    DayTrait.LOW_MOOD -> "lower mood"
    DayTrait.HIGH_SPEND -> "more spending"
    DayTrait.LOW_SPEND -> "less spending"
    DayTrait.HIGH_COMPLETION -> "more habits done"
    DayTrait.LOW_COMPLETION -> "fewer habits done"
}

internal fun dayTypeDescription(traits: List<DayTrait>): String {
    if (traits.isEmpty()) return "Close to your average day."
    val phrases = traits.map(::traitPhrase)
    val joined = when (phrases.size) {
        1 -> phrases[0]
        2 -> "${phrases[0]} and ${phrases[1]}"
        else -> phrases.dropLast(1).joinToString(", ") + " and " + phrases.last()
    }
    return joined.replaceFirstChar { it.uppercase() } + " than usual."
}

private val HeuristicNames = mapOf(
    "BalancedDay" to "Balanced days",
    "StressedSpendingDay" to "Stressed spending days",
    "ProductiveDay" to "Productive days",
    "MixedDay" to "Mixed days",
)

private val NameRules: List<Pair<Set<DayTrait>, String>> = listOf(
    setOf(DayTrait.HIGH_MOOD, DayTrait.HIGH_COMPLETION) to "Great days",
    setOf(DayTrait.LOW_MOOD, DayTrait.LOW_COMPLETION) to "Tough days",
    setOf(DayTrait.LOW_MOOD, DayTrait.HIGH_SPEND) to "Stress-spending days",
    setOf(DayTrait.HIGH_COMPLETION) to "Productive days",
    setOf(DayTrait.LOW_COMPLETION) to "Off-track days",
    setOf(DayTrait.HIGH_SPEND) to "Big-spend days",
    setOf(DayTrait.LOW_SPEND) to "Low-spend days",
    setOf(DayTrait.HIGH_MOOD) to "Good-mood days",
    setOf(DayTrait.LOW_MOOD) to "Low-mood days",
    emptySet<DayTrait>() to "Typical days",
)

/** Readable names for day types, in the same order as [profiles]. */
internal fun dayTypeNames(profiles: List<DayTypeProfile>): List<String> {
    class Named(val base: String, val unused: List<DayTrait>, val fixed: Boolean)

    val named = profiles.map { profile ->
        val fixed = HeuristicNames[profile.label]
        if (fixed != null) {
            Named(fixed, emptyList(), true)
        } else {
            val traits = profile.traits.toSet()
            val rule = NameRules.first { traits.containsAll(it.first) }
            Named(rule.second, profile.traits.filter { it !in rule.first }, false)
        }
    }

    val baseCounts = named.groupingBy { it.base }.eachCount()
    val withTraits = named.map { n ->
        if (!n.fixed && (baseCounts[n.base] ?: 0) >= 2 && n.unused.isNotEmpty()) {
            n.base + ", " + traitPhrase(n.unused.first())
        } else {
            n.base
        }
    }

    val finalCounts = withTraits.groupingBy { it }.eachCount()
    val seen = mutableMapOf<String, Int>()
    return withTraits.map { name ->
        if ((finalCounts[name] ?: 0) >= 2) {
            val index = (seen[name] ?: 0) + 1
            seen[name] = index
            "$name $index"
        } else {
            name
        }
    }
}

data class CalendarCell(val dateString: String, val typeIndex: Int?)

/** Weeks as columns of 7 cells, Monday to Sunday; padding cells are null. */
internal fun calendarWeeks(
    dates: List<String>,
    typeIndexByDate: Map<String, Int>,
): List<List<CalendarCell?>> {
    if (dates.isEmpty()) return emptyList()
    val leading = DateStringUtils.parse(dates.first()).dayOfWeek.value - 1
    val cells: List<CalendarCell?> =
        List(leading) { null } + dates.map { CalendarCell(it, typeIndexByDate[it]) }
    return cells.chunked(7).map { week ->
        if (week.size < 7) week + List(7 - week.size) { null } else week
    }
}
