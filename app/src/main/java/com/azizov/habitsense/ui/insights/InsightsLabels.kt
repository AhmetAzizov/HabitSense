package com.azizov.habitsense.ui.insights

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
