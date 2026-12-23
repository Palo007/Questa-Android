package com.example.saga.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface LanternDao {
    @Query("SELECT * FROM saga_state WHERE id = 1")
    fun observeState(): Flow<SagaStateEntity?>

    @Query("SELECT * FROM saga_state WHERE id = 1")
    suspend fun state(): SagaStateEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putState(state: SagaStateEntity)

    @Query("SELECT * FROM ember_credit ORDER BY localDay, taskId")
    fun observeCredits(): Flow<List<EmberCreditEntity>>

    @Query("SELECT * FROM ember_credit ORDER BY localDay, taskId")
    suspend fun credits(): List<EmberCreditEntity>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun addCredits(credits: List<EmberCreditEntity>)

    @Query("SELECT * FROM saga_choice ORDER BY seq")
    fun observeChoices(): Flow<List<SagaChoiceEntity>>

    @Query("SELECT * FROM saga_choice ORDER BY seq")
    suspend fun choices(): List<SagaChoiceEntity>

    @Insert
    suspend fun addChoice(choice: SagaChoiceEntity): Long

    @Query("SELECT * FROM saga_memory ORDER BY seq")
    fun observeMemories(): Flow<List<SagaMemoryEntity>>

    @Query("SELECT * FROM saga_memory ORDER BY seq")
    suspend fun memories(): List<SagaMemoryEntity>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun addMemory(memory: SagaMemoryEntity)

    @Query("SELECT * FROM saga_item ORDER BY seq")
    fun observeItems(): Flow<List<SagaItemEntity>>

    @Query("SELECT * FROM saga_item ORDER BY seq")
    suspend fun items(): List<SagaItemEntity>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun addItem(item: SagaItemEntity)

    @Query("DELETE FROM saga_state")
    suspend fun clearState()

    @Query("DELETE FROM ember_credit")
    suspend fun clearCredits()

    @Query("DELETE FROM saga_choice")
    suspend fun clearChoices()

    @Query("DELETE FROM saga_memory")
    suspend fun clearMemories()

    @Query("DELETE FROM saga_item")
    suspend fun clearItems()

    @Query("SELECT * FROM strike ORDER BY at, eventKey")
    fun observeStrikes(): Flow<List<StrikeEntity>>

    @Query("SELECT * FROM strike ORDER BY at, eventKey")
    suspend fun strikes(): List<StrikeEntity>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun addStrikes(strikes: List<StrikeEntity>)

    @Query("SELECT * FROM shade ORDER BY stage")
    fun observeShades(): Flow<List<ShadeEntity>>

    @Query("SELECT * FROM shade ORDER BY stage")
    suspend fun shades(): List<ShadeEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putShade(shade: ShadeEntity)

    @Query("SELECT * FROM road_find ORDER BY localDay")
    fun observeFinds(): Flow<List<FindEntity>>

    @Query("SELECT * FROM road_find ORDER BY localDay")
    suspend fun finds(): List<FindEntity>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun addFinds(finds: List<FindEntity>)

    @Query("DELETE FROM strike")
    suspend fun clearStrikes()

    @Query("DELETE FROM shade")
    suspend fun clearShades()

    @Query("DELETE FROM road_find")
    suspend fun clearFinds()
}
