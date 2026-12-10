package com.ai.assistance.quro.agent.runtime

import com.ai.assistance.quro.data.model.SubAgentDefinition
import com.ai.assistance.quro.logging.AppLogger
import java.util.UUID
import java.util.concurrent.CopyOnWriteArraySet
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/**
 * S2: the `agents` table becomes a real read/write directory.
 *
 * Two directions:
 *  - `SubAgentDefinition` (the provider-config roster the user edits) is the
 *    identity source: name/description/instructions/model/role/capabilities/
 *    resident flag are written into `agents` on every sync.
 *  - supervisor-owned runtime columns (state, heartbeat_at, restart_count,
 *    home_session_id) are preserved across syncs; they are not derived from
 *    the config blob.
 *
 * [residentSessionIds] is the read model `ChatViewModelStore` uses to keep the
 * resident pool out of LRU eviction. It is a copy-on-write set updated after
 * every sync / reconcile / home-session bind, so the eviction path never does
 * database I/O on the main thread.
 */
object AgentDirectory {

    private const val TAG = "AgentDirectory"

    @Volatile private var dao: AgentRuntimeDao? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val residentSessions = CopyOnWriteArraySet<String>()

    fun install(dao: AgentRuntimeDao) {
        this.dao = dao
        scope.launch { runCatching { refreshResidents() } }
    }

    internal fun daoOrNull(): AgentRuntimeDao? = dao

    /** Sessions in the resident pool; never evicted by LRU or memory pressure. */
    fun residentSessionIds(): Set<String> = residentSessions

    /**
     * [T-resident-cap] 常驻子代理会话数量上限。
     *
     * 子代理改成一律常驻（resident=1）之后，跑完也不会自动关，活着的会话只增不减——
     * 不加闸会一直吃内存。这里设上限：到线就拒绝新派活，提醒助理先 `status` 查一遍、
     * 把跑完的 `cancel` 掉，再派新的。数字取和名册上限一致（10），宽裕但不放任。
     * 计数来自 [residentSessions]（由 refreshResidents 按 DB 里 resident=1 的行刷新），
     * 可能比实际晚一拍，但作为闸门够用。
     */
    const val MAX_RESIDENTS = 10

    fun residentAtCapacity(): Boolean = residentSessions.size >= MAX_RESIDENTS

    fun isResidentSession(sessionId: String?): Boolean =
        sessionId != null && sessionId in residentSessions

    /** Fire-and-forget roster sync; failures must never break startup. */
    fun syncFromDefinitions(definitions: List<SubAgentDefinition>) {
        if (dao == null) return
        val copy = definitions.toList()
        scope.launch {
            runCatching { sync(copy) }
                .onFailure { AppLogger.warning(TAG, "roster sync failed: ${it.message}") }
        }
    }

    internal suspend fun sync(definitions: List<SubAgentDefinition>, now: Long = System.currentTimeMillis()) {
        val target = dao ?: return
        for (def in definitions) {
            val existing = target.agent(def.id)
            val entity = AgentEntity(
                id = def.id,
                name = def.name,
                description = def.description,
                instructions = def.instructions,
                modelGroupId = def.modelGroupId,
                thinkingLevelOverride = def.thinkingLevelOverride?.name,
                isBuiltIn = if (def.isBuiltIn) 1 else 0,
                sortOrder = def.sortOrder,
                role = def.role.ifBlank { "helper" },
                capabilities = JSONArray(def.capabilities).toString(),
                homeSessionId = existing?.homeSessionId ?: def.homeSessionId,
                state = existing?.state ?: AgentState.IDLE.wire,
                heartbeatAt = existing?.heartbeatAt ?: now,
                restartCount = existing?.restartCount ?: 0,
                // [T-assistant-owns-children] 子代理一律常驻：会话不自动关、
                // 不被 LRU 淘汰、空闲也不注销。生命周期只由主代理决定
                // （subagent_task 的 status / resume / cancel），不是巡检说了算。
                // 定义里的 resident 字段保留只为兼容老数据，不再参与判定。
                resident = 1,
                createdAt = existing?.createdAt ?: now,
                updatedAt = now,
            )
            target.upsertAgent(entity)
        }
        refreshResidents()
        AppLogger.info(TAG, "roster synced: ${definitions.size} agent(s), ${residentSessions.size} resident session(s)")
    }

    internal suspend fun refreshResidents() {
        val target = dao ?: return
        val sessions = target.residentAgents().mapNotNull { it.homeSessionId }
        residentSessions.clear()
        residentSessions.addAll(sessions)
    }

    /**
     * Binds an agent's home session the first time it actually runs. Called
     * from `AgentJobRegistry.markRunning` (not from the UI) so the roster and
     * the resident pool describe real sessions.
     */
    fun bindHomeSession(agentName: String?, sessionId: String?) {
        if (agentName.isNullOrBlank() || sessionId.isNullOrBlank() || dao == null) return
        scope.launch {
            runCatching {
                val target = dao ?: return@runCatching
                val row = target.agentByName(agentName) ?: return@runCatching
                if (row.homeSessionId == sessionId) return@runCatching
                target.updateAgentHomeSession(row.id, sessionId, System.currentTimeMillis())
                refreshResidents()
                AppLogger.info(TAG, "agent ${row.id.take(8)} home session=${sessionId.take(8)}")
            }.onFailure { AppLogger.warning(TAG, "bind home session failed: ${it.message}") }
        }
    }

    /**
     * Cold-start reconciliation:
     *  - every `agent_tasks` row left `running` by the previous process is
     *    closed as `failed` with a reason (it cannot still be running) and an
     *    event is appended;
     *  - every resident agent is put back to `idle` with a fresh heartbeat.
     *
     * Sessions and checkpoints are untouched, which is what makes the stop /
     * reconcile pair safe to run on every launch.
     */
    fun reconcileColdStart(now: Long = System.currentTimeMillis()) {
        if (dao == null) return
        scope.launch {
            runCatching { reconcile(now) }
                .onFailure { AppLogger.warning(TAG, "cold-start reconcile failed: ${it.message}") }
        }
    }

    internal suspend fun reconcile(now: Long): ReconcileReport {
        val target = dao ?: return ReconcileReport(0, 0)
        var residents = 0
        for (agent in target.residentAgents()) {
            target.updateAgentRuntime(agent.id, AgentState.IDLE.wire, now, agent.restartCount, now)
            target.insertEvent(event(agent, "agent.reconciled", now, "cold start"))
            residents++
        }
        var tasks = 0
        for (task in target.runningTasks()) {
            target.closeInterruptedTask(task.id, AgentState.FAILED.wire, INTERRUPTED_REASON, now)
            target.insertEvent(
                AgentEventEntity(
                    id = UUID.randomUUID().toString(),
                    taskId = task.id,
                    correlationId = task.correlationId,
                    type = "task.reconciled",
                    payloadJson = JSONObject()
                        .put("reason", INTERRUPTED_REASON)
                        .put("previousState", task.state)
                        .toString(),
                    createdAt = now,
                ),
            )
            tasks++
        }
        refreshResidents()
        if (residents > 0 || tasks > 0) {
            AppLogger.info(TAG, "cold start: $residents resident agent(s) → idle, $tasks running task(s) closed")
        }
        return ReconcileReport(residents, tasks)
    }

    internal suspend fun apply(row: AgentEntity, decision: AgentDecision, now: Long) {
        val target = dao ?: return
        when (decision) {
            AgentDecision.None -> Unit
            is AgentDecision.Heartbeat ->
                target.updateAgentRuntime(row.id, decision.state, decision.at, row.restartCount, now)
            is AgentDecision.Degraded -> {
                target.updateAgentRuntime(row.id, AgentState.DEGRADED.wire, row.heartbeatAt, row.restartCount, now)
                target.insertEvent(
                    event(row, "agent.degraded", now, "stale ${decision.staleMs}ms"),
                )
            }
            is AgentDecision.Restart -> {
                // Heartbeat intentionally NOT moved: the next backoff is measured
                // from the same origin, which is what spaces attempts correctly.
                target.updateAgentRuntime(row.id, AgentState.RUNNING.wire, row.heartbeatAt, decision.restartCount, now)
                target.insertEvent(
                    event(row, "agent.restarted", now, "attempt ${decision.restartCount} after ${decision.backoffMs}ms"),
                )
            }
            is AgentDecision.Failed -> {
                target.updateAgentRuntime(row.id, AgentState.FAILED.wire, row.heartbeatAt, row.restartCount, now)
                target.insertEvent(event(row, "agent.failed", now, decision.reason))
            }
            is AgentDecision.StopIdle -> {
                // State only: session, messages and checkpoints stay on disk.
                target.updateAgentRuntime(row.id, AgentState.STOPPED.wire, row.heartbeatAt, row.restartCount, now)
                target.insertEvent(event(row, "agent.stopped_idle", now, "idle ${decision.idleMs}ms"))
            }
        }
    }

    private fun event(agent: AgentEntity, type: String, now: Long, detail: String): AgentEventEntity =
        AgentEventEntity(
            id = UUID.randomUUID().toString(),
            taskId = agent.id,
            correlationId = agent.homeSessionId,
            type = type,
            payloadJson = JSONObject()
                .put("agent", agent.name)
                .put("role", agent.role)
                .put("state", agent.state)
                .put("restartCount", agent.restartCount)
                .put("detail", detail)
                .toString(),
            createdAt = now,
        )

    internal const val INTERRUPTED_REASON = "interrupted by process restart"
}

data class ReconcileReport(val residentAgents: Int, val interruptedTasks: Int)
