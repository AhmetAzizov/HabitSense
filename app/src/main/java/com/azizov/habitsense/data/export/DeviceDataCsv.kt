package com.azizov.habitsense.data.export

import com.azizov.habitsense.data.local.entity.HabitEntity
import com.azizov.habitsense.domain.model.DailyData
import java.security.MessageDigest
import java.util.Locale

/** One exported habit column: [name] is the sanitized, unique header; [createdAtDateString] is its creation date. */
data class DeviceDataHabit(
    val name: String,
    val createdAtDateString: String
)

/** One exported day. [habitCells] follows the habit column order: null = not created yet. */
data class DeviceDataDay(
    val dateString: String,
    val hasLog: Boolean,
    val mood: Int?,
    val expenseAmounts: List<Double>,
    val habitCells: List<Boolean?>
)

data class DeviceDataSnapshot(
    val habits: List<DeviceDataHabit>,
    val days: List<DeviceDataDay>
)

/**
 * Plain-text snapshot of the on-device database for offline evaluation (debug export, read by
 * `DeviceDataEvaluationInstrumentedTest`). One row per calendar day, contiguous:
 *
 * `date,has_log,mood,expense_count,expense_total,expense_amounts,<habit 1>,...`
 *
 * - `has_log`: 1 if the day has any habit log row, a mood or an expense (a habit with no log counts as
 *   missed, so this separates "logged, not done" days from days the app was not used).
 * - `mood`: 1..5 or empty. `expense_amounts`: each amount, `;`-separated, empty when none.
 * - Habit cells: empty before the habit's creation date, else 1 (done) or 0 (missed or no log).
 *
 * The habit column order is the order passed to [build]; habit ids are not exported.
 */
object DeviceDataCsv {
    const val FORMAT_VERSION = 1
    val FIXED_COLUMNS = listOf("date", "has_log", "mood", "expense_count", "expense_total", "expense_amounts")

    /** Header names: no comma, quote or line break; blank becomes `habit_<n>`; duplicates get ` (2)`, ` (3)`. */
    fun uniqueHabitNames(rawNames: List<String>): List<String> {
        val used = FIXED_COLUMNS.toMutableSet()
        return rawNames.mapIndexed { index, raw ->
            val base = raw.replace(Regex("[,\"\\r\\n]"), " ")
                .replace(Regex("\\s+"), " ")
                .trim()
                .ifEmpty { "habit_${index + 1}" }
            var name = base
            var suffix = 2
            while (name in used) {
                name = "$base ($suffix)"
                suffix++
            }
            used += name
            name
        }
    }

    /**
     * Builds the snapshot for [days] (contiguous, as from `buildDailyDataRange`). Habits created after the last
     * day are left out (they have no cell in the window); the rest keep [habits]' order.
     */
    fun snapshotOf(
        habits: List<HabitEntity>,
        days: List<DailyData>,
        expenseAmountsByDate: Map<String, List<Double>>,
        habitLogDates: Set<String>
    ): DeviceDataSnapshot {
        require(days.isNotEmpty()) { "no days to export" }
        val endDate = days.last().dateString
        val exported = habits.filter { it.createdAtDateString <= endDate }
        val names = uniqueHabitNames(exported.map { it.name })
        val exportDays = days.map { day ->
            val amounts = expenseAmountsByDate[day.dateString].orEmpty()
            require(amounts.size == day.expenseCount) { "expense rows changed during export on ${day.dateString}" }
            DeviceDataDay(
                dateString = day.dateString,
                hasLog = day.dateString in habitLogDates || day.mood != null || amounts.isNotEmpty(),
                mood = day.mood,
                expenseAmounts = amounts,
                habitCells = exported.map { day.completionFor(it.id) }
            )
        }
        return DeviceDataSnapshot(
            habits = exported.zip(names) { habit, name -> DeviceDataHabit(name, habit.createdAtDateString) },
            days = exportDays
        )
    }

    fun build(snapshot: DeviceDataSnapshot): String = buildString {
        append((FIXED_COLUMNS + snapshot.habits.map { it.name }).joinToString(","))
        append('\n')
        snapshot.days.forEach { day ->
            require(day.habitCells.size == snapshot.habits.size) { "cell count mismatch on ${day.dateString}" }
            val cells = listOf(
                day.dateString,
                if (day.hasLog) "1" else "0",
                day.mood?.toString().orEmpty(),
                day.expenseAmounts.size.toString(),
                day.expenseAmounts.sum().toString(),
                day.expenseAmounts.joinToString(";")
            ) + day.habitCells.map { cell ->
                when (cell) {
                    null -> ""
                    true -> "1"
                    false -> "0"
                }
            }
            append(cells.joinToString(","))
            append('\n')
        }
    }

    fun parse(text: String): DeviceDataSnapshot {
        val lines = text.lines().filter { it.isNotBlank() }
        require(lines.isNotEmpty()) { "empty device data CSV" }
        val header = lines.first().split(',')
        require(header.take(FIXED_COLUMNS.size) == FIXED_COLUMNS) { "unexpected header: ${lines.first()}" }
        val names = header.drop(FIXED_COLUMNS.size)

        val days = lines.drop(1).map { line ->
            // Kotlin's split keeps trailing empty cells (habits not created yet).
            val parts = line.split(',')
            require(parts.size == header.size) { "bad row: $line" }
            val amounts = parts[5].takeIf { it.isNotEmpty() }?.split(';')?.map { it.toDouble() }.orEmpty()
            require(amounts.size == parts[3].toInt()) { "expense_count does not match amounts: $line" }
            DeviceDataDay(
                dateString = parts[0],
                hasLog = when (parts[1]) {
                    "1" -> true
                    "0" -> false
                    else -> throw IllegalArgumentException("bad has_log in $line")
                },
                mood = parts[2].takeIf { it.isNotEmpty() }?.toInt(),
                expenseAmounts = amounts,
                habitCells = parts.drop(FIXED_COLUMNS.size).map { cell ->
                    when (cell) {
                        "" -> null
                        "1" -> true
                        "0" -> false
                        else -> throw IllegalArgumentException("bad habit cell '$cell' in $line")
                    }
                }
            )
        }
        val habits = names.mapIndexed { index, name ->
            val firstActive = days.indexOfFirst { it.habitCells[index] != null }
            require(firstActive >= 0) { "habit '$name' is never active" }
            require(days.drop(firstActive).all { it.habitCells[index] != null }) {
                "habit '$name': empty cells must form a prefix"
            }
            DeviceDataHabit(name, days[firstActive].dateString)
        }
        return DeviceDataSnapshot(habits, days)
    }

    /**
     * SHA-256 over what the strategies see: per day the date, mood, expense count, expense total (6 decimals,
     * so summation order does not matter) and each habit's [DailyData.completionFor] in [habitIdsInColumnOrder].
     * Habit ids differ after a reload, so habits are identified by column position.
     */
    fun fingerprint(days: List<DailyData>, habitIdsInColumnOrder: List<Long>): String {
        val canonical = buildString {
            days.forEach { day ->
                append(day.dateString).append('|')
                append(day.mood?.toString() ?: "-").append('|')
                append(day.expenseCount).append('|')
                append(String.format(Locale.US, "%.6f", day.expenseTotal)).append('|')
                habitIdsInColumnOrder.forEach { habitId ->
                    append(
                        when (day.completionFor(habitId)) {
                            null -> '-'
                            true -> '1'
                            false -> '0'
                        }
                    )
                }
                append('\n')
            }
        }
        val digest = MessageDigest.getInstance("SHA-256").digest(canonical.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    /** Flat JSON written next to the CSV; the evaluation test checks [fingerprint] after reloading the CSV. */
    fun summaryJson(snapshot: DeviceDataSnapshot, fingerprint: String, exportedAt: String): String {
        val days = snapshot.days
        val fields = linkedMapOf<String, Any>(
            "formatVersion" to FORMAT_VERSION,
            "exportedAt" to exportedAt,
            "startDate" to days.first().dateString,
            "endDate" to days.last().dateString,
            "dayCount" to days.size,
            "habitCount" to snapshot.habits.size,
            "loggedDays" to days.count { it.hasLog },
            "moodDays" to days.count { it.mood != null },
            "expenseCount" to days.sumOf { it.expenseAmounts.size },
            "fingerprint" to fingerprint
        )
        return fields.entries.joinToString(",\n", prefix = "{\n", postfix = "\n}\n") { (key, value) ->
            val json = if (value is String) "\"$value\"" else value.toString()
            "  \"$key\": $json"
        }
    }
}
