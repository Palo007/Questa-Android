package com.example.saga.data

import androidx.room.Entity
import androidx.room.PrimaryKey

/** The canonical text of the game without the growing lists, which have their own tables. */
@Entity(tableName = "game_head")
data class GameHeadEntity(
    @PrimaryKey val id: Int = 1,
    val text: String,
)

@Entity(tableName = "game_day")
data class GameDayEntity(
    @PrimaryKey val day: Int,
    val back: Boolean,
)

@Entity(tableName = "game_day_task", primaryKeys = ["day", "task"])
data class GameDayTaskEntity(
    val day: Int,
    val task: String,
    val virtue: String,
)

@Entity(tableName = "game_strike", primaryKeys = ["day", "task", "stage"])
data class GameStrikeEntity(
    val day: Int,
    val task: String,
    val stage: Long,
    val strikes: Long,
    val taps: Long,
)

@Entity(tableName = "game_find")
data class GameFindEntity(
    @PrimaryKey val day: Int,
    val find: String,
)

/** The one row of the local notes; see [LanternLocal]. */
@Entity(tableName = "game_local")
data class GameLocalEntity(
    @PrimaryKey val id: Int = 1,
    val known: String?,
    val pending: String?,
    val linkNo: Long,
    val playSeq: Long,
    val sentSeq: Long,
    val continued: Boolean,
    val newer: Boolean,
    val lastError: String?,
    val badRev: String?,
    val deathNoted: Boolean,
    val comebackSeed: String?,
    val comebackAt: Long,
    val pausedFrom: Int,
    val pausedTo: Int,
)

/** See [StrikeNote]; [names] is a JSON array. */
@Entity(tableName = "strike_note", primaryKeys = ["day", "task"])
data class StrikeNoteEntity(
    val day: Int,
    val task: String,
    val title: String,
    val names: String,
)
