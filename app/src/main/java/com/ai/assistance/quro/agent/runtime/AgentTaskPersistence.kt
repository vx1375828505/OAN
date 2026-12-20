package com.ai.assistance.quro.agent.runtime

import com.ai.assistance.quro.agent.jobs.AgentJob
import com.ai.assistance.quro.agent.jobs.AgentJobOrigin
import com.ai.assistance.quro.agent.jobs.AgentJobRegistry
import com.ai.assistance.quro.agent.jobs.AgentJobState
import com.ai.assistance.quro.agent.jobs.AgentJobTarget
import com.ai.assistance.quro.agent.jobs.AgentJobThen
import com.ai.assistance.quro.agent.jobs.AgentJobTrigger
import com.ai.assistance.quro.logging.AppLogger
import java.util.UUID
import java.util.concurrent.Executors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/**
 * S0 double-write bridge between [AgentJobRegistry] (memory, authoritative)
 * and the five new Room tables.
 *
 * ## Why the write is asynchronous even though the call sites are synchronous
 *
 * Room refuses database I/O on the main thread, and every registry mutation
 * happens there (agent loop, Compose, RPC dispatch). Blocking the caller with
 * runBlocking would either throw or stall a frame, so each call snapshots the
 * job and enqueues the mirror write. The registry's own behaviour never
 * depends on the result: a failed mirror write is logged and dropped, because
 * S0 must be behaviour-zero-change and the in-memory registry remains the
 * source of truth.
 *
 * ## Ordering
 *
 * All writes run on ONE dedicated thread, so register → markRunning → finish
 * land in that order and the final row is never overwritten by an older
 * snapshot. A plain Dispatchers.IO launch would allow the reorder.
 */
object AgentTaskPersistence {

    private const val TAG = "AgentTaskPersistence"

    @Volatile
    private var dao: AgentRuntimeDao? = null

    private val dispatcher = Executors
        .newSingleThreadExecutor { runnable -> Thread(runnable, "agent-runtime-db") }
        .asCoroutineDispatcher()

    private val scope = CoroutineScope(SupervisorJob() + dispatcher)

    /**
     * Install the DAO and register this bridge with the in-memory registry.
     * Called once from MinisApp after the database has been opened, so no
     * write can happen before the v14 → v15 migration has run.
     */
    fun install(dao: AgentRuntimeDao) {
        this.dao = dao
        AgentJobRegistry.persistence = this
    }

    fun onRegistered(job: AgentJob) = mirror(job) { d ->
        d.upsertTask(job.toRow())
        d.insertEvent(
            job.event(
                type = "task.registered",
                nowMs = job.createdAtMs,
                payload = JSONObject()
                    .put("state", job.state.wire)
                    .put("origin", job.origin.wire)
                    .put("title", job.title),
            ),
        )
    }

    fun onRunning(job: AgentJob) = mirror(job) { d ->
        d.upsertTask(job.toRow())
        d.insertEvent(
            job.event(
                type = "task.running",
                nowMs = job.startedAtMs ?: System.currentTimeMillis(),
                payload = JSONObject()
                    .put("state", job.state.wire)
                    .put("runSessionId", job.runSessionId)
                    .put("firedCount", job.firedCount),
            ),
        )
    }

    fun onFinished(job: AgentJob) = mirror(job) { d ->
        val row = job.toRow()
        d.upsertTask(row)
        d.insertEvent(
            job.event(
                type = "task.finished",
                nowMs = job.finishedAtMs ?: System.currentTimeMillis(),
                payload = JSONObject()
                    .put("state", job.state.wire)
                    .put("resultChars", job.resultText?.length ?: 0)
                    .put("elapsedMs", job.elapsedMs ?: 0L),
            ),
        )
        // [OAO] 单次交付回执：仅终态且有来源主会话时写入一条幂等留痕事件（固定主键防重复）。
        // 不唤醒主 Agent、不自动再派任务。
        DeliveryReceipt.fromTaskRow(row)?.let { receipt ->
            d.insertEvent(DeliveryReceipt.toEvent(receipt))
        }
    }

    /**
     * [T-task-board] 派活时的授权：认领了哪些资料、允许写哪些目录。
     *
     * 这两样只在派活参数里，`agent_tasks` 没有对应列；加列要做 Room 迁移，
     * 而事件表本来就是"任务生命周期的追加日志"，记一条 `task.grant` 正合适，
     * 任务栏页按任务 id 读回来即可，不动表结构。
     */
    fun onGrant(
        job: AgentJob,
        claimPaths: List<String>,
        writePaths: List<String>,
        /** [T-subagent-tools-grant] 总管这次点名给的工具；协作动态卡片上显示。 */
        tools: List<String> = emptyList(),
        /** [T-subagent-acceptance] 验收点：怎样算这件活做完；协作动态卡片上显示。 */
        acceptance: List<String> = emptyList(),
    ) = mirror(job) { d ->
        d.insertEvent(
            job.event(
                type = TaskBoard.EVENT_GRANT,
                nowMs = System.currentTimeMillis(),
                payload = JSONObject()
                    .put("claim", JSONArray(claimPaths))
                    .put("write_paths", JSONArray(writePaths))
                    .put("tools", JSONArray(tools))
                    .put("acceptance", JSONArray(acceptance)),
            ),
        )
    }

    /**
     * [T-collab-feed] 协作动态的一条记录（AI 的一句话摘要、用户的留言）。直接写事件表，
     * 不经过内存里的任务表：任务结束以后也能补记。
     */
    fun recordCollab(
        taskId: String,
        correlationId: String?,
        type: String,
        payload: JSONObject,
        /** 写入成功后回调（在写库线程上）：比如刷新总管那段对话的留言缓存。 */
        then: (() -> Unit)? = null,
    ) {
        val target = dao ?: return
        scope.launch {
            runCatching {
                target.insertEvent(
                    AgentEventEntity(
                        id = UUID.randomUUID().toString(),
                        taskId = taskId,
                        correlationId = correlationId,
                        type = type,
                        payloadJson = payload.toString(),
                        createdAt = System.currentTimeMillis(),
                    ),
                )
                then?.invoke()
            }.onFailure { AppLogger.warning(TAG, "collab $type ${taskId.take(8)} failed: ${it.message}") }
        }
    }

    /**
     * [T-subagent-tool-request] 协作动态里和某次派活挂钩的一条记录（子代理申请、总管批准），
     * 关联 id 与派活授权同一个口径，续跑也归到同一张卡上。
     */
    fun onCollabEvent(job: AgentJob, type: String, payload: JSONObject) = mirror(job) { d ->
        d.insertEvent(job.event(type = type, nowMs = System.currentTimeMillis(), payload = payload))
    }

    private fun mirror(job: AgentJob, block: suspend (AgentRuntimeDao) -> Unit) {
        val target = dao ?: return
        scope.launch {
            runCatching { block(target) }
                .onFailure { AppLogger.warning(TAG, "mirror ${job.id.take(8)} failed: ${it.message}") }
        }
    }
}

// ── Row / event mapping ─────────────────────────────────────────────────

private val AgentJobOrigin.wire: String get() = name.lowercase()

private val AgentJobTrigger.kind: String
    get() = when (this) {
        AgentJobTrigger.Immediate -> "immediate"
        is AgentJobTrigger.Once -> "once"
        is AgentJobTrigger.Loop -> "loop"
        is AgentJobTrigger.OnCompletion -> "on_completion"
    }

private fun AgentJobTrigger.toJson(): String = when (this) {
    AgentJobTrigger.Immediate -> JSONObject().put("kind", "immediate").toString()
    is AgentJobTrigger.Once -> JSONObject().put("kind", "once").put("afterMs", afterMs).toString()
    is AgentJobTrigger.Loop ->
        JSONObject().put("kind", "loop").put("intervalMs", intervalMs).put("count", count).toString()
    is AgentJobTrigger.OnCompletion ->
        JSONObject().put("kind", "on_completion").put("ofJobId", ofJobId).toString()
}

private val AgentJobTarget.kind: String
    get() = when (this) {
        AgentJobTarget.New -> "new"
        is AgentJobTarget.FollowUp -> "follow_up"
        is AgentJobTarget.Rerun -> "rerun"
        is AgentJobTarget.ChildOfCurrent -> "child_of_current"
    }

private val AgentJobTarget.targetSessionIdOrNull: String?
    get() = when (this) {
        AgentJobTarget.New -> null
        is AgentJobTarget.FollowUp -> sessionId
        is AgentJobTarget.Rerun -> sessionId
        is AgentJobTarget.ChildOfCurrent -> parentSessionId
    }

private val AgentJobTarget.targetMessageIdOrNull: String?
    get() = (this as? AgentJobTarget.Rerun)?.messageId

private val AgentJobThen.kind: String
    get() = when (this) {
        AgentJobThen.None -> "none"
        is AgentJobThen.FollowUpParent -> "follow_up_parent"
    }

/**
 * One immutable snapshot, taken at a write point. [correlationId] groups a
 * delegation's rows across resumes: the parent's tool-use id when there is one,
 * otherwise the task's own id (a root/scheduled run has no parent tool call).
 */
private fun AgentJob.toRow(): AgentTaskEntity {
    val child = target as? AgentJobTarget.ChildOfCurrent
    return AgentTaskEntity(
        id = id,
        correlationId = correlationId ?: child?.parentToolUseId ?: id,
        parentSessionId = target.parentSessionIdOrNull,
        runSessionId = runSessionId,
        parentToolUseId = child?.parentToolUseId,
        title = title,
        label = label,
        origin = origin.wire,
        triggerKind = trigger.kind,
        triggerJson = trigger.toJson(),
        targetKind = target.kind,
        targetSessionId = target.targetSessionIdOrNull,
        targetMessageId = target.targetMessageIdOrNull,
        agentName = agentName,
        prompt = prompt,
        thenKind = then.kind,
        thenTemplate = (then as? AgentJobThen.FollowUpParent)?.template,
        state = state.wire,
        priority = priority,
        attempts = firedCount,
        maxAttempts = maxAttempts,
        deadlineAt = deadlineAt,
        firedCount = firedCount,
        remaining = remaining,
        progressLevel = progressLevel,
        modelOrigin = modelOrigin,
        tierUsed = tierUsed,
        summaryLine = summaryLine,
        wasResumed = if (wasResumed) 1 else 0,
        resultText = resultText,
        lastError = if (state == AgentJobState.FAILED) resultText else null,
        createdAt = createdAtMs,
        updatedAt = finishedAtMs ?: startedAtMs ?: System.currentTimeMillis(),
        startedAt = startedAtMs,
        finishedAt = finishedAtMs,
    )
}

private fun AgentJob.event(type: String, nowMs: Long, payload: JSONObject): AgentEventEntity {
    val child = target as? AgentJobTarget.ChildOfCurrent
    return AgentEventEntity(
        id = UUID.randomUUID().toString(),
        taskId = id,
        correlationId = correlationId ?: child?.parentToolUseId ?: id,
        type = type,
        payloadJson = payload.toString(),
        createdAt = nowMs,
    )
}
