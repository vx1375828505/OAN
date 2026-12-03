package com.ai.assistance.quro.agent.runtime

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * S0 persistent runtime, table 2 of 5: one row per agent task.
 *
 * `id` is the existing in-memory `AgentJob.id`, so the registry and the table
 * describe the same object. `correlation_id` groups the rows that belong to one
 * logical delegation across retries/resumes; for a child of the current turn it
 * is the parent's `tool_use` id, otherwise it falls back to the task id.
 *
 * The in-memory registry stays authoritative in S0. Every column here is a
 * snapshot at the three write points (register / markRunning / finish), not a
 * new source the rest of the app reads.
 *
 * All NOT NULL columns are written by the persistence bridge, never defaulted
 * by SQLite: the entity declares no `defaultValue`, so the migration SQL and
 * Room's generated schema agree exactly.
 */
@Entity(
    tableName = "agent_tasks",
    indices = [
        Index(value = ["correlation_id"], name = "index_agent_tasks_correlation_id"),
        Index(value = ["state"], name = "index_agent_tasks_state"),
        Index(value = ["parent_session_id"], name = "index_agent_tasks_parent_session_id"),
        Index(value = ["run_session_id"], name = "index_agent_tasks_run_session_id"),
        Index(value = ["deadline_at"], name = "index_agent_tasks_deadline_at"),
    ],
)
data class AgentTaskEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "correlation_id") val correlationId: String,
    @ColumnInfo(name = "parent_session_id") val parentSessionId: String? = null,
    @ColumnInfo(name = "run_session_id") val runSessionId: String? = null,
    @ColumnInfo(name = "parent_tool_use_id") val parentToolUseId: String? = null,
    val title: String,
    val label: String? = null,
    /** AgentJobOrigin name: TOOL / CLI / SHORTCUT / SCHEDULED. */
    val origin: String,
    /** Immediate / Once / Loop / OnCompletion. */
    @ColumnInfo(name = "trigger_kind") val triggerKind: String,
    /** Full trigger args (afterMs, intervalMs, count, ofJobId) as JSON. */
    @ColumnInfo(name = "trigger_json") val triggerJson: String,
    /** New / FollowUp / Rerun / ChildOfCurrent. */
    @ColumnInfo(name = "target_kind") val targetKind: String,
    @ColumnInfo(name = "target_session_id") val targetSessionId: String? = null,
    @ColumnInfo(name = "target_message_id") val targetMessageId: String? = null,
    @ColumnInfo(name = "agent_name") val agentName: String? = null,
    val prompt: String? = null,
    /** None / FollowUpParent. */
    @ColumnInfo(name = "then_kind") val thenKind: String,
    @ColumnInfo(name = "then_template") val thenTemplate: String? = null,
    /** AgentJobState.wire: pending / running / done / cancelled / failed / timeout. */
    val state: String,
    val priority: Int = 0,
    /** Execution attempts so far; mirrors AgentJob.firedCount at each write. */
    val attempts: Int = 0,
    @ColumnInfo(name = "max_attempts") val maxAttempts: Int? = null,
    /** Wall-clock budget end, epoch millis. Null until a producer sets one. */
    @ColumnInfo(name = "deadline_at") val deadlineAt: Long? = null,
    @ColumnInfo(name = "fired_count") val firedCount: Int = 0,
    val remaining: Int? = null,
    @ColumnInfo(name = "progress_level") val progressLevel: String = "none",
    @ColumnInfo(name = "model_origin") val modelOrigin: String? = null,
    @ColumnInfo(name = "tier_used") val tierUsed: String? = null,
    @ColumnInfo(name = "summary_line") val summaryLine: String? = null,
    /** 1 when this run resumes an interrupted child; INTEGER, not BOOLEAN. */
    @ColumnInfo(name = "was_resumed") val wasResumed: Int = 0,
    @ColumnInfo(name = "result_text") val resultText: String? = null,
    @ColumnInfo(name = "last_error") val lastError: String? = null,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
    @ColumnInfo(name = "started_at") val startedAt: Long? = null,
    @ColumnInfo(name = "finished_at") val finishedAt: Long? = null,
)
