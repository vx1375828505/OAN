package com.ai.assistance.quro.agent.runtime

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * S0 persistent runtime, table 5 of 5: append-only task lifecycle log.
 *
 * Every state-transition entry written by the registry bridge lands here, so
 * a task's history can be reconstructed even after the in-memory registry has
 * pruned it. `correlation_id` is duplicated from the task row on purpose: an
 * event query across one delegation must not need to join `agent_tasks`, which
 * may have been pruned or replaced on resume.
 */
@Entity(
    tableName = "agent_events",
    indices = [
        Index(value = ["task_id"], name = "index_agent_events_task_id"),
        Index(value = ["correlation_id"], name = "index_agent_events_correlation_id"),
        Index(value = ["created_at"], name = "index_agent_events_created_at"),
    ],
)
data class AgentEventEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "task_id") val taskId: String,
    @ColumnInfo(name = "correlation_id") val correlationId: String? = null,
    /** Dotted event name, e.g. task.registered / task.running / task.finished. */
    val type: String,
    @ColumnInfo(name = "payload_json") val payloadJson: String? = null,
    @ColumnInfo(name = "created_at") val createdAt: Long,
)
