package com.azizov.habitsense.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Update
import com.azizov.habitsense.data.local.entity.HabitEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface HabitDao {
    /** Creates a habit. Fails with SQLiteConstraintException if the id already exists; use [update] to edit. */
    @Insert
    suspend fun insert(habit: HabitEntity): Long

    @Insert
    suspend fun insertAll(habits: List<HabitEntity>): List<Long>

    /** Edits an existing habit in place; its logs are kept. Returns the number of rows updated (0 if the id does not exist). */
    @Update
    suspend fun update(habit: HabitEntity): Int

    /** Deletes the habit and, through the habit_logs foreign key (CASCADE), all of its logs. */
    @Query("DELETE FROM habits WHERE id = :habitId")
    suspend fun deleteById(habitId: Long): Int

    @Query("SELECT * FROM habits ORDER BY id ASC")
    suspend fun getAll(): List<HabitEntity>

    @Query("SELECT * FROM habits ORDER BY id ASC")
    fun observeAll(): Flow<List<HabitEntity>>

    @Query("SELECT * FROM habits WHERE id = :habitId")
    suspend fun getById(habitId: Long): HabitEntity?

    @Query("DELETE FROM habits")
    suspend fun deleteAll()
}
