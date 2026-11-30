package com.azizov.habitsense

import android.content.Context
import android.database.sqlite.SQLiteConstraintException
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.azizov.habitsense.data.local.HabitSenseDatabase
import com.azizov.habitsense.data.local.entity.HabitEntity
import com.azizov.habitsense.data.local.entity.HabitLogEntity
import com.azizov.habitsense.data.local.entity.MoodLogEntity
import com.azizov.habitsense.domain.ai.StrategyFactory
import com.azizov.habitsense.domain.ai.StrategyMode
import com.azizov.habitsense.domain.ai.complex.TfliteHabitPredictor
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DataLayerSafetyInstrumentedTest {
    private lateinit var context: Context
    private lateinit var database: HabitSenseDatabase
    private var factory: StrategyFactory? = null

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        database = Room.inMemoryDatabaseBuilder(context, HabitSenseDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() {
        factory?.close()
        factory = null
        database.close()
    }

    private suspend fun logCount(habitId: Long): Int =
        database.habitLogDao()
            .getBetweenDates("2026-01-01", "2026-01-31")
            .count { it.habitId == habitId }

    private suspend fun seedHabitWithThreeLogs(): Long {
        val id = database.habitDao().insert(
            HabitEntity(name = "Read", createdAtDateString = "2026-01-01")
        )
        database.habitLogDao().insert(HabitLogEntity(habitId = id, dateString = "2026-01-01", completed = true))
        database.habitLogDao().insert(HabitLogEntity(habitId = id, dateString = "2026-01-02", completed = true))
        database.habitLogDao().insert(HabitLogEntity(habitId = id, dateString = "2026-01-03", completed = false))
        return id
    }

    @Test
    fun habitUpdate_keepsLogs() = runBlocking {
        val id = seedHabitWithThreeLogs()
        val updated = database.habitDao().update(
            HabitEntity(id = id, name = "Read more", createdAtDateString = "2026-01-01")
        )
        assertEquals(1, updated)
        assertEquals("Read more", database.habitDao().getById(id)!!.name)
        assertEquals(3, logCount(id))
    }

    @Test
    fun habitInsert_withExistingId_failsAndKeepsLogs() = runBlocking {
        val id = seedHabitWithThreeLogs()
        try {
            database.habitDao().insert(
                HabitEntity(id = id, name = "X", createdAtDateString = "2026-01-01")
            )
            fail("Expected SQLiteConstraintException")
        } catch (_: SQLiteConstraintException) {
            // expected
        }
        assertEquals("Read", database.habitDao().getById(id)!!.name)
        assertEquals(3, logCount(id))
    }

    @Test
    fun habitDeleteById_cascadesLogs() = runBlocking {
        val id = seedHabitWithThreeLogs()
        val otherId = database.habitDao().insert(
            HabitEntity(name = "Other", createdAtDateString = "2026-01-01")
        )
        database.habitLogDao().insert(
            HabitLogEntity(habitId = otherId, dateString = "2026-01-04", completed = true)
        )

        assertEquals(1, database.habitDao().deleteById(id))
        assertNull(database.habitDao().getById(id))
        assertEquals(0, logCount(id))
        assertEquals(1, logCount(otherId))
    }

    @Test
    fun habitLogInsert_sameDay_replacesValueInOneRow() = runBlocking {
        val id = database.habitDao().insert(
            HabitEntity(name = "Read", createdAtDateString = "2026-01-01")
        )
        database.habitLogDao().insert(HabitLogEntity(habitId = id, dateString = "2026-01-01", completed = true))
        database.habitLogDao().insert(HabitLogEntity(habitId = id, dateString = "2026-01-01", completed = false))

        val rows = database.habitLogDao().getByDate("2026-01-01").filter { it.habitId == id }
        assertEquals(1, rows.size)
        assertEquals(false, rows.single().completed)
        assertNotNull(database.habitDao().getById(id))
    }

    @Test
    fun moodInsert_sameDay_keepsOneRow() = runBlocking {
        database.moodLogDao().insert(MoodLogEntity(dateString = "2026-01-01", mood = 2))
        database.moodLogDao().insert(MoodLogEntity(dateString = "2026-01-01", mood = 4))

        assertEquals(4, database.moodLogDao().getByDate("2026-01-01")!!.mood)
        assertEquals(1, database.moodLogDao().getBetweenDates("2026-01-01", "2026-01-31").size)
    }

    @Test
    fun strategyFactory_cachesAndClosesTflitePredictor() = runBlocking {
        val f = StrategyFactory(context)
        factory = f

        val first = f.habitPredictor(StrategyMode.COMPLEX) as TfliteHabitPredictor
        val second = f.habitPredictor(StrategyMode.COMPLEX) as TfliteHabitPredictor
        assertSame(first, second)

        f.close()
        try {
            first.predict(emptyList(), "2026-01-08", listOf(1L))
            fail("Expected IllegalStateException after close")
        } catch (_: IllegalStateException) {
            // expected
        }

        val fresh = f.habitPredictor(StrategyMode.COMPLEX) as TfliteHabitPredictor
        assertTrue(fresh !== first)
        assertTrue(fresh.isModelLoaded)

        f.close()
        factory = null
    }
}
