package com.ai.assistance.quro.agent.runtime

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy

/**
 * S0 persistent runtime DAO.
 *
 * Write-only on purpose. S0's contract is "the tables exist and reflect the
 * in-memory registry"; no screen or loop reads them yet, so exposing read
 * queries now would invite callers to depend on a shape the later stages will
 * still change.
 *
 * All methods are suspending and therefore run off the main thread via Room's
 * own executor; [AgentTaskPersistence] serializes its calls on one thread so
 * the register → running → finish sequence cannot be reordered.
 */
@Dao
interface AgentRuntimeDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAgent(agent: AgentEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertTask(task: AgentTaskEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertMessage(message: AgentMessageEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertCheckpoint(checkpoint: AgentCheckpointEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertEvent(event: AgentEventEntity)
}
