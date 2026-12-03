package com.ai.assistance.quro.agent.runtime

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * S0 persistent runtime, table 3 of 5: messages produced inside one task.
 *
 * `content` carries the same parts JSON the chat transcript uses, so a row can
 * be rendered by the existing block renderer when a later stage reads it.
 * `seq` orders messages within the task without relying on timestamps, which
 * can collide.
 *
 * No foreign key, deliberately: task rows are the durable record and message
 * rows must never be able to cascade-delete them (or vice versa) during a
 * partial write.
 */
@Entity(
    tableName = "agent_messages",
    indices = [
        Index(value = ["task_id"], name = "index_agent_messages_task_id"),
        Index(value = ["task_id", "seq"], name = "index_agent_messages_task_id_seq"),
    ],
)
data class AgentMessageEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "task_id") val taskId: String,
    /** user / assistant / tool / system. */
    val role: String,
    val content: String,
    val seq: Int,
    /** Raw usage JSON, as persisted on chat messages; null when unknown. */
    @ColumnInfo(name = "token_usage") val tokenUsage: String? = null,
    @ColumnInfo(name = "created_at") val createdAt: Long,
)
