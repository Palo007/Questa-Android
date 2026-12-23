package com.example.saga.data

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import kotlinx.serialization.Serializable

/** The one row of `saga_state`. These classes are also the body of the save file. */
@Serializable
@Entity(tableName = "saga_state")
data class SagaStateEntity(
    @PrimaryKey val id: Int = 1,
    /** `yyyymmdd`: embers are counted from this day. */
    val startDay: Int,
    val embersSpent: Int = 0,
    val classId: String? = null,
    /** Prologue scenes finished. */
    val prologueWalked: Int = 0,
    /** Road positions finished. */
    val walked: Int = 0,
    val openSceneId: String? = null,
    /** "prologue", "comeback", "welcomeBack" or "road"; set with [openSceneId]. */
    val openKind: String? = null,
    val openSeed: Long = 0,
    /** `saga_choice.seq` of the open scene's choice, once made. */
    val openResultId: Long? = null,
    val comebackPending: Boolean = false,
    val deathNoted: Boolean = false,
    val welcomePending: Boolean = false,
    /** `yyyymmdd` of the last pause; 0 = none. A pause still running has [pausedTo] 0. */
    val pausedFrom: Int = 0,
    val pausedTo: Int = 0,
    /** Stage number whose skill use is spent; 0 = none. */
    val skillUsedStage: Int = 0,
    /** JSON object: word key -> what the user wrote. */
    val wordsJson: String = "{}",
    /** JSON object: tagId -> virtue id. */
    val tagLinksJson: String = "{}",
)

/** One task counted on one local day; the columns of the engine's `Credit`. */
@Serializable
@Entity(
    tableName = "ember_credit",
    primaryKeys = ["localDay", "taskId"],
    indices = [Index(value = ["eventKey"], unique = true)],
)
data class EmberCreditEntity(
    val localDay: Int,
    val taskId: String,
    val eventKey: String,
    val embers: Int,
    val virtue: String? = null,
)

/** One per played scene, in play order. */
@Serializable
@Entity(tableName = "saga_choice")
data class SagaChoiceEntity(
    @PrimaryKey(autoGenerate = true) val seq: Long = 0,
    val sceneId: String,
    val choiceId: String,
    /** Null without a roll. */
    val tier: String? = null,
    val die1: Int = 0,
    val die2: Int = 0,
    val bonus: Int = 0,
    val target: Int = 0,
    val skillUsed: Boolean = false,
    val at: Long,
)

@Serializable
@Entity(tableName = "saga_memory", indices = [Index(value = ["memoryId"], unique = true)])
data class SagaMemoryEntity(
    @PrimaryKey(autoGenerate = true) val seq: Long = 0,
    val memoryId: String,
)

@Serializable
@Entity(tableName = "saga_item", indices = [Index(value = ["itemId"], unique = true)])
data class SagaItemEntity(
    @PrimaryKey(autoGenerate = true) val seq: Long = 0,
    val itemId: String,
)
