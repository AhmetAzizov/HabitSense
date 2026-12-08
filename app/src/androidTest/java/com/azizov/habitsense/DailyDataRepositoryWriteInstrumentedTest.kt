package com.azizov.habitsense

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.azizov.habitsense.data.local.HabitSenseDatabase
import com.azizov.habitsense.data.repository.DailyDataRepository
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DailyDataRepositoryWriteInstrumentedTest {
    private lateinit var database: HabitSenseDatabase
    private lateinit var repository: DailyDataRepository

    @Before
    fun setUp() {
        val context: Context = ApplicationProvider.getApplicationContext()
        database = Room.inMemoryDatabaseBuilder(context, HabitSenseDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repository = DailyDataRepository(
            habitDao = database.habitDao(),
            habitLogDao = database.habitLogDao(),
            moodLogDao = database.moodLogDao(),
            expenseLogDao = database.expenseLogDao()
        )
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun addHabit_trimsName() = runBlocking {
        repository.addHabit("  Read  ", "2026-01-01")
        val habits = repository.observeHabits().first()
        assertEquals(1, habits.size)
        assertEquals("Read", habits[0].name)
    }

    @Test
    fun addHabit_blankNameOrInvalidDateThrowsAndInsertsNothing() = runBlocking {
        try {
            repository.addHabit("   ", "2026-01-01")
            fail("expected IllegalArgumentException")
        } catch (_: IllegalArgumentException) {
        }
        try {
            repository.addHabit("Read", "2026-13-01")
            fail("expected IllegalArgumentException")
        } catch (_: IllegalArgumentException) {
        }
        assertTrue(repository.observeHabits().first().isEmpty())
    }

    @Test
    fun setHabitCompletion_twiceSameDayLeavesOneRowCompletedFalse() = runBlocking {
        val habitId = repository.addHabit("Read", "2026-01-01")
        val d = "2026-01-05"
        repository.setHabitCompletion(habitId, d, completed = true)
        repository.setHabitCompletion(habitId, d, completed = false)
        val logs = repository.observeHabitLogs(d, d).first()
        assertEquals(1, logs.size)
        assertEquals(false, logs[0].completed)
    }

    @Test
    fun setHabitCompletion_beforeCreatedAtOrUnknownHabitThrows() = runBlocking {
        val habitId = repository.addHabit("Read", "2026-01-10")
        try {
            repository.setHabitCompletion(habitId, "2026-01-05", completed = true)
            fail("expected IllegalArgumentException")
        } catch (_: IllegalArgumentException) {
        }
        try {
            repository.setHabitCompletion(999L, "2026-01-10", completed = true)
            fail("expected IllegalArgumentException")
        } catch (_: IllegalArgumentException) {
        }
        assertTrue(repository.observeHabitLogs("2026-01-01", "2026-01-31").first().isEmpty())
    }

    @Test
    fun setMood_validatesRangeAndReplacesSameDay() = runBlocking {
        val d = "2026-01-01"
        try {
            repository.setMood(d, 0)
            fail("expected IllegalArgumentException")
        } catch (_: IllegalArgumentException) {
        }
        try {
            repository.setMood(d, 6)
            fail("expected IllegalArgumentException")
        } catch (_: IllegalArgumentException) {
        }
        repository.setMood(d, 2)
        repository.setMood(d, 4)
        val moods = repository.observeMoodLogs(d, d).first()
        assertEquals(1, moods.size)
        assertEquals(4, moods[0].mood)
    }

    @Test
    fun addExpense_validatesAmountAndAllowsMultiplePerDay() = runBlocking {
        val d = "2026-01-01"
        for (bad in listOf(0.0, -1.0, Double.NaN)) {
            try {
                repository.addExpense(d, bad, note = null)
                fail("expected IllegalArgumentException for $bad")
            } catch (_: IllegalArgumentException) {
            }
        }
        repository.addExpense(d, 10.0, note = null)
        repository.addExpense(d, 5.0, note = "  ")
        val expenses = repository.observeExpenses(d, d).first()
        assertEquals(2, expenses.size)
        assertNull(expenses.find { it.amount == 5.0 }!!.note)
    }

    @Test
    fun deleteExpense_removesRowAndReturnsBoolean() = runBlocking {
        val id = repository.addExpense("2026-01-01", 12.5, note = "coffee")
        assertTrue(repository.deleteExpense(id))
        assertFalse(repository.deleteExpense(id))
        assertTrue(repository.observeExpenses("2026-01-01", "2026-01-01").first().isEmpty())
    }

    @Test
    fun observeExpenses_invalidRangeThrowsBeforeCollection() {
        try {
            repository.observeExpenses("2026-01-02", "2026-01-01")
            fail("expected IllegalArgumentException")
        } catch (_: IllegalArgumentException) {
        }
    }

    @Test
    fun getEarliestDateString_returnsMinAcrossTables() = runBlocking {
        assertNull(repository.getEarliestDateString())

        repository.addHabit("Read", "2026-01-05")
        repository.setMood("2026-01-03", mood = 3)
        repository.addExpense("2026-01-04", 5.0, note = null)

        assertEquals("2026-01-03", repository.getEarliestDateString())
    }

    @Test
    fun observeDailyDataRange_matchesBuildDailyDataRange() = runBlocking {
        val habitAId = repository.addHabit("Read", "2026-01-01")
        val habitBId = repository.addHabit("Run", "2026-01-03")
        repository.setHabitCompletion(habitAId, "2026-01-01", completed = true)
        repository.setHabitCompletion(habitAId, "2026-01-02", completed = false)
        repository.setHabitCompletion(habitBId, "2026-01-03", completed = true)
        repository.setMood("2026-01-02", mood = 4)
        repository.addExpense("2026-01-03", 10.0, note = null)

        val start = "2026-01-01"
        val end = "2026-01-04"
        val observed = repository.observeDailyDataRange(start, end).first()
        val built = repository.buildDailyDataRange(start, end)
        assertEquals(built, observed)
        assertEquals(4, observed.size)

        val day01 = observed[0]
        assertEquals("2026-01-01", day01.dateString)
        assertTrue(habitAId in day01.activeHabitIds)
        assertFalse(habitBId in day01.activeHabitIds)

        val day02 = observed[1]
        assertFalse(habitBId in day02.activeHabitIds)
        assertEquals(4, day02.mood)

        val day04 = observed[3]
        assertEquals("2026-01-04", day04.dateString)
        assertNull(day04.mood)
        assertEquals(0, day04.expenseCount)
        assertTrue(habitAId in day04.activeHabitIds)
        assertTrue(habitBId in day04.activeHabitIds)
        assertEquals(false, day04.completionFor(habitAId))
        assertEquals(false, day04.completionFor(habitBId))
    }
}
