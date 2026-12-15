package com.azizov.habitsense.data.export

import com.azizov.habitsense.data.local.entity.HabitEntity
import com.azizov.habitsense.domain.model.DailyData
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceDataCsvTest {
    private val habits = listOf(
        HabitEntity(id = 10, name = "Gym, morning", createdAtDateString = "2026-01-01"),
        HabitEntity(id = 11, name = "Read", createdAtDateString = "2026-01-02"),
        HabitEntity(id = 12, name = "Later", createdAtDateString = "2026-02-01")
    )

    private val days = listOf(
        DailyData("2026-01-01", mapOf(10L to true), setOf(10L), mood = 4, expenseTotal = 0.0, expenseCount = 0),
        DailyData("2026-01-02", mapOf(10L to false, 11L to false), setOf(10L, 11L), mood = null, expenseTotal = 0.0, expenseCount = 0),
        DailyData("2026-01-03", mapOf(10L to false, 11L to true), setOf(10L, 11L), mood = 2, expenseTotal = 15.75, expenseCount = 2)
    )

    private val amounts = mapOf("2026-01-03" to listOf(12.5, 3.25))

    @Test
    fun snapshotOf_dropsHabitsCreatedAfterWindow_andMarksLoggedDays() {
        val snapshot = DeviceDataCsv.snapshotOf(habits, days, amounts, habitLogDates = emptySet())

        assertEquals(listOf("Gym morning", "Read"), snapshot.habits.map { it.name })
        assertEquals(listOf("2026-01-01", "2026-01-02"), snapshot.habits.map { it.createdAtDateString })
        assertEquals(listOf(true, null), snapshot.days[0].habitCells)
        // Day 2 has no mood, no expense and no habit log row: not logged, both habits missed.
        assertFalse(snapshot.days[1].hasLog)
        assertEquals(listOf(false, false), snapshot.days[1].habitCells)
        assertTrue(snapshot.days[2].hasLog)

        val withLogRow = DeviceDataCsv.snapshotOf(habits, days, amounts, habitLogDates = setOf("2026-01-02"))
        assertTrue(withLogRow.days[1].hasLog)
    }

    @Test(expected = IllegalArgumentException::class)
    fun snapshotOf_rejectsExpenseCountMismatch() {
        DeviceDataCsv.snapshotOf(habits, days, mapOf("2026-01-03" to listOf(15.75)), emptySet())
    }

    @Test
    fun buildThenParse_roundTrips() {
        val snapshot = DeviceDataCsv.snapshotOf(habits, days, amounts, setOf("2026-01-02"))
        val csv = DeviceDataCsv.build(snapshot)

        assertEquals(
            "date,has_log,mood,expense_count,expense_total,expense_amounts,Gym morning,Read",
            csv.lines().first()
        )
        assertEquals("2026-01-01,1,4,0,0.0,,1,", csv.lines()[1])
        assertEquals("2026-01-03,1,2,2,15.75,12.5;3.25,0,1", csv.lines()[3])
        assertEquals(snapshot, DeviceDataCsv.parse(csv))
    }

    @Test
    fun uniqueHabitNames_sanitizesAndDeduplicates() {
        assertEquals(
            listOf("Run", "Run (2)", "habit_3", "a b", "mood (2)", "Run (3)"),
            DeviceDataCsv.uniqueHabitNames(listOf("Run", "Run", "  ", "a,\"b\"", "mood", " Run "))
        )
    }

    @Test(expected = IllegalArgumentException::class)
    fun parse_rejectsGapInHabitColumn() {
        DeviceDataCsv.parse(
            "date,has_log,mood,expense_count,expense_total,expense_amounts,A\n" +
                "2026-01-01,0,,0,0.0,,1\n" +
                "2026-01-02,0,,0,0.0,,\n"
        )
    }

    @Test
    fun fingerprint_dependsOnValuesAndColumnOrder_notOnSumRounding() {
        val ids = listOf(10L, 11L)
        val base = DeviceDataCsv.fingerprint(days, ids)

        assertEquals(64, base.length)
        assertEquals(base, DeviceDataCsv.fingerprint(days.map { it.copy() }, ids))
        val roundingNoise = days.mapIndexed { i, d -> if (i == 2) d.copy(expenseTotal = 15.75 + 1e-12) else d }
        assertEquals(base, DeviceDataCsv.fingerprint(roundingNoise, ids))

        assertNotEquals(base, DeviceDataCsv.fingerprint(days, ids.reversed()))
        assertNotEquals(base, DeviceDataCsv.fingerprint(days.mapIndexed { i, d -> if (i == 1) d.copy(mood = 3) else d }, ids))
    }

    @Test
    fun summaryJson_holdsCountsAndFingerprint() {
        val snapshot = DeviceDataCsv.snapshotOf(habits, days, amounts, emptySet())
        val json = DeviceDataCsv.summaryJson(snapshot, "abc", "2026-12-12T10:00:00+03:00")

        assertTrue(json.contains("\"formatVersion\": 1"))
        assertTrue(json.contains("\"startDate\": \"2026-01-01\""))
        assertTrue(json.contains("\"dayCount\": 3"))
        assertTrue(json.contains("\"habitCount\": 2"))
        assertTrue(json.contains("\"loggedDays\": 2"))
        assertTrue(json.contains("\"expenseCount\": 2"))
        assertTrue(json.contains("\"fingerprint\": \"abc\""))
    }
}
