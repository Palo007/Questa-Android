package com.example.saga.data

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query

/** Rows only; [LanternStore] makes a game of them. */
@Dao
interface LanternDao {
    @Query("SELECT * FROM game_head WHERE id = 1")
    suspend fun head(): GameHeadEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putHead(row: GameHeadEntity)

    @Query("DELETE FROM game_head")
    suspend fun clearHead()

    @Query("SELECT * FROM game_day ORDER BY day")
    suspend fun days(): List<GameDayEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putDays(rows: List<GameDayEntity>)

    @Delete
    suspend fun deleteDays(rows: List<GameDayEntity>)

    @Query("DELETE FROM game_day")
    suspend fun clearDays()

    @Query("SELECT * FROM game_day_task ORDER BY day, task")
    suspend fun dayTasks(): List<GameDayTaskEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putDayTasks(rows: List<GameDayTaskEntity>)

    @Delete
    suspend fun deleteDayTasks(rows: List<GameDayTaskEntity>)

    @Query("DELETE FROM game_day_task")
    suspend fun clearDayTasks()

    @Query("SELECT * FROM game_strike ORDER BY day, task, stage")
    suspend fun strikes(): List<GameStrikeEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putStrikes(rows: List<GameStrikeEntity>)

    @Delete
    suspend fun deleteStrikes(rows: List<GameStrikeEntity>)

    @Query("DELETE FROM game_strike")
    suspend fun clearStrikes()

    @Query("SELECT * FROM game_find ORDER BY day")
    suspend fun finds(): List<GameFindEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putFinds(rows: List<GameFindEntity>)

    @Delete
    suspend fun deleteFinds(rows: List<GameFindEntity>)

    @Query("DELETE FROM game_find")
    suspend fun clearFinds()

    @Query("SELECT * FROM game_local WHERE id = 1")
    suspend fun local(): GameLocalEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putLocal(row: GameLocalEntity)

    @Query("DELETE FROM game_local")
    suspend fun clearLocal()

    @Query("SELECT * FROM strike_note ORDER BY day, task")
    suspend fun notes(): List<StrikeNoteEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putNotes(rows: List<StrikeNoteEntity>)

    @Delete
    suspend fun deleteNotes(rows: List<StrikeNoteEntity>)

    @Query("DELETE FROM strike_note")
    suspend fun clearNotes()
}
