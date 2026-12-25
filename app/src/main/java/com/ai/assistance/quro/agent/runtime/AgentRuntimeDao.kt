package com.ai.assistance.quro.agent.runtime

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query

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
interface AgentRuntimeDao : CheckpointStore {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAgent(agent: AgentEntity)

    // ── S2 roster / supervisor ──────────────────────────────────────────

    @Query("SELECT * FROM agents ORDER BY sort_order ASC, name ASC")
    suspend fun agents(): List<AgentEntity>

    @Query("SELECT * FROM agents WHERE id = :id LIMIT 1")
    suspend fun agent(id: String): AgentEntity?

    @Query("SELECT * FROM agents WHERE name = :name LIMIT 1")
    suspend fun agentByName(name: String): AgentEntity?

    @Query("SELECT * FROM agents WHERE resident = 1")
    suspend fun residentAgents(): List<AgentEntity>

    @Query(
        "UPDATE agents SET state = :state, heartbeat_at = :heartbeatAt, " +
            "restart_count = :restartCount, updated_at = :now WHERE id = :id",
    )
    suspend fun updateAgentRuntime(
        id: String,
        state: String,
        heartbeatAt: Long?,
        restartCount: Int,
        now: Long,
    )

    @Query("UPDATE agents SET home_session_id = :sessionId, updated_at = :now WHERE id = :id")
    suspend fun updateAgentHomeSession(id: String, sessionId: String, now: Long)

    /** [T-task-board] 任务栏：最近的任务，新的在前。 */
    @Query("SELECT * FROM agent_tasks ORDER BY created_at DESC LIMIT :limit")
    suspend fun recentTasks(limit: Int): List<AgentTaskEntity>

    /** [T-task-board] 某类事件，限定在给定的一批任务里（任务栏读 task.grant 用）。 */
    @Query("SELECT * FROM agent_events WHERE type = :type AND task_id IN (:taskIds) ORDER BY created_at ASC")
    suspend fun eventsOfType(type: String, taskIds: List<String>): List<AgentEventEntity>

    // ── [T-collab-feed] 协作动态 ──────────────────────────────────────────
    @Query("SELECT * FROM agent_tasks WHERE id = :id LIMIT 1")
    suspend fun task(id: String): AgentTaskEntity?

    /** job_id 前缀查找（总管常只抄前几位）；多于 1 条说明前缀不唯一。 */
    @Query("SELECT * FROM agent_tasks WHERE id LIKE :prefix || '%' ORDER BY created_at DESC LIMIT 2")
    suspend fun tasksByIdPrefix(prefix: String): List<AgentTaskEntity>

    @Query("SELECT * FROM agent_tasks WHERE parent_session_id = :sessionId ORDER BY created_at DESC LIMIT :limit")
    suspend fun tasksOfParent(sessionId: String, limit: Int): List<AgentTaskEntity>

    @Query("SELECT * FROM agent_events WHERE type IN (:types) AND task_id IN (:taskIds) ORDER BY created_at ASC")
    suspend fun eventsOfTypes(types: List<String>, taskIds: List<String>): List<AgentEventEntity>

    @Query("SELECT * FROM agent_events WHERE type IN (:types) AND correlation_id = :correlationId ORDER BY created_at ASC")
    suspend fun eventsOfCorrelation(types: List<String>, correlationId: String): List<AgentEventEntity>

    @Query("SELECT * FROM agent_tasks WHERE state = 'running'")
    suspend fun runningTasks(): List<AgentTaskEntity>

    @Query(
        "UPDATE agent_tasks SET state = :state, last_error = :error, " +
            "finished_at = :now, updated_at = :now WHERE id = :id",
    )
    suspend fun closeInterruptedTask(id: String, state: String, error: String, now: Long)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertTask(task: AgentTaskEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertMessage(message: AgentMessageEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertCheckpoint(checkpoint: AgentCheckpointEntity)

    // ── S4 checkpoints ──────────────────────────────────────────────────

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    override suspend fun saveCheckpoint(checkpoint: AgentCheckpointEntity)

    @Query(
        "SELECT * FROM agent_checkpoints WHERE agent_id = :agentId AND task_id = :taskId " +
            "ORDER BY seq DESC LIMIT 1",
    )
    override suspend fun latestCheckpoint(agentId: String, taskId: String): AgentCheckpointEntity?

    @Query(
        "SELECT * FROM agent_checkpoints WHERE agent_id = :agentId AND task_id = :taskId ORDER BY seq ASC",
    )
    override suspend fun checkpoints(agentId: String, taskId: String): List<AgentCheckpointEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertEvent(event: AgentEventEntity)

    @Query("SELECT * FROM agent_events ORDER BY created_at DESC LIMIT :limit")
    suspend fun recentEvents(limit: Int): List<AgentEventEntity>

    // ── S1 durable bus ──────────────────────────────────────────────────

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertBusOutbox(row: AgentBusOutboxEntity)

    /**
     * Returns the new row id, or -1 when (msg_id, consumer) already exists.
     * Room returns -1 for a conflict with [OnConflictStrategy.IGNORE].
     */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun claimBusInbox(row: AgentBusInboxEntity): Long

    @Query("SELECT COUNT(*) FROM agent_bus_inbox WHERE msg_id = :msgId AND consumer = :consumer")
    suspend fun busInboxCount(msgId: String, consumer: String): Int

    @Query("SELECT * FROM agent_bus_outbox WHERE state = 'pending' ORDER BY created_at ASC")
    suspend fun pendingBusOutbox(): List<AgentBusOutboxEntity>

    @Query("SELECT * FROM agent_bus_outbox WHERE msg_id = :msgId LIMIT 1")
    suspend fun busOutbox(msgId: String): AgentBusOutboxEntity?

    /** Every ledger row for one job (task_id), so a receipt transition
     *  keyed by jobId lands on the same msgId row(s) it was queued as. */
    @Query("SELECT * FROM agent_bus_outbox WHERE task_id = :taskId AND kind = :kind ORDER BY created_at ASC")
    suspend fun busOutboxByTask(taskId: String, kind: String): List<AgentBusOutboxEntity>

    /** Child results a previous process left mid-receipt: pending or
     *  queued in a prompt queue that died with it, or received by a
     *  turn that never reported completion. Pending is included so
     *  recovery can reconcile a persisted termination receipt that a
     *  crash left ahead of the row before the pending scan would
     *  redeliver the same msgId. Recovery must resolve these, never
     *  leave them queued/received forever. */
    @Query(
        "SELECT * FROM agent_bus_outbox WHERE kind = 'child_result' " +
            "AND state IN ('pending', 'queued', 'received', 'delivered') ORDER BY created_at ASC",
    )
    suspend fun unfinishedChildResults(): List<AgentBusOutboxEntity>

    /** Drop a dedup claim so a recovered queued envelope can be
     *  redelivered exactly once after its prompt queue was lost. */
    @Query("DELETE FROM agent_bus_inbox WHERE msg_id = :msgId AND consumer = :consumer")
    suspend fun deleteBusInbox(msgId: String, consumer: String)

    @Query("SELECT * FROM agent_bus_outbox WHERE state = 'dead' ORDER BY updated_at DESC LIMIT :limit")
    suspend fun deadLetterBus(limit: Int): List<AgentBusOutboxEntity>

    @Query("SELECT COUNT(*) FROM agent_bus_outbox WHERE state = 'dead'")
    suspend fun deadLetterCount(): Int

    @Query(
        "UPDATE agent_bus_outbox SET state = :state, attempts = :attempts, " +
            "last_error = :lastError, updated_at = :now, delivered_at = :deliveredAt " +
            "WHERE msg_id = :msgId",
    )
    suspend fun updateBusState(
        msgId: String,
        state: String,
        attempts: Int,
        lastError: String?,
        now: Long,
        deliveredAt: Long?,
    )
}
