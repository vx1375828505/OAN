package com.ai.assistance.quro.agent.runtime

import org.json.JSONObject

/**
 * [T-task-board] 任务栏的数据层：把 `agent_tasks` 一行 + 它的 `task.grant` 事件
 * 拼成界面要的一张卡——**谁做、做什么、领了什么料、写到哪、状态、结果**。
 *
 * 2026-12-09 设计定稿「数据库板块作废 → 任务栏（持久任务状态：谁做/领了什么料/写到哪/验收点/结果）」。
 * 这是第一版：五项里「验收点」软件里还没有任何地方记录，先不显示，等定了它从哪来再补。
 *
 * 纯函数，不碰 Android，单测直接喂实体。
 */
object TaskBoard {

    /** 派活授权事件的类型名，写入方 [AgentTaskPersistence.onGrant] 与读取方共用这一处。 */
    const val EVENT_GRANT = "task.grant"

    /** [T-collab-feed] 总管用 `collab_note` 补的一句话状态摘要（负载：summary、waiting_on_user）。 */
    const val EVENT_COLLAB_NOTE = "collab.note"

    /** [T-collab-feed] 用户在协作动态卡片里的留言（负载：text）。 */
    const val EVENT_USER_NOTE = "collab.user_note"

    /** 读卡片要用到的全部事件类型。 */
    val CARD_EVENT_TYPES = listOf(
        EVENT_GRANT, EVENT_COLLAB_NOTE, EVENT_USER_NOTE,
        // [T-subagent-tool-request] 子代理中途申请、总管批准
        ToolGrantHub.EVENT_TOOL_REQUEST, ToolGrantHub.EVENT_TOOL_GRANT,
    )

    /**
     * [T-collab-feed] 协作动态上给用户看的状态：主人 12-10 定的「完成 / 卡住 / 等你」，
     * 加上还在跑的「进行中」。
     */
    enum class BoardState { RUNNING, WAITING, STUCK, DONE }

    /** 任务栏一次最多列多少条：只看最近的，历史太长没意义。 */
    const val DEFAULT_LIMIT = 50

    /** 结果预览最多几个字：卡片上只给个大概，点开看全文。 */
    const val RESULT_PREVIEW_CHARS = 160

    enum class Status { PENDING, RUNNING, DONE, FAILED, CANCELLED, TIMEOUT, UNKNOWN }

    data class Card(
        val taskId: String,
        /** 同一次派活（含续跑）共用的 id；跨天接续按它去重，只看最新那次。 */
        val correlationId: String = taskId,
        /** 谁做：子代理名；空 = 助理自带的通用手。 */
        val agentName: String?,
        /** 做什么：派活时的标题。 */
        val title: String,
        val status: Status,
        /** 领了什么料：认领的资料路径（派活时最多 8 份）。 */
        val claimPaths: List<String>,
        /** 写到哪：允许写入的目录；空 = 只读。 */
        val writePaths: List<String>,
        /** 有没有授权记录。旧任务（任务栏上线前派的）没有，界面要说"无记录"而不是"只读"。 */
        val grantKnown: Boolean,
        /** 结果全文（完成时）或错误（失败时）；还在跑时为空。 */
        val result: String?,
        val createdAt: Long,
        val finishedAt: Long?,
        /** 子代理跑在哪个会话里，界面可据此跳过去看过程。 */
        val runSessionId: String?,
        /** 父会话：是哪段对话里派出去的。 */
        val parentSessionId: String?,
        /** [T-subagent-tools-grant] 总管这次点名给的工具（技能 id / MCP 服务器 id / browser）。 */
        val tools: List<String> = emptyList(),
        /** [T-collab-feed] 总管补的一句话摘要（最新一条）；没补过为 null。 */
        val summary: String? = null,
        /** [T-collab-feed] 总管标了「等你拍板」（最新一条摘要为准）。 */
        val waitingOnUser: Boolean = false,
        /** [T-collab-feed] 用户在这张卡上的留言条数。 */
        val userNoteCount: Int = 0,
    ) {
        /** [T-collab-feed] 给用户看的状态。还在跑的一律「进行中」；失败、超时 =「卡住」。 */
        val boardState: BoardState
            get() = when (status) {
                Status.PENDING, Status.RUNNING -> BoardState.RUNNING
                Status.FAILED, Status.TIMEOUT -> BoardState.STUCK
                Status.DONE, Status.CANCELLED, Status.UNKNOWN ->
                    if (waitingOnUser) BoardState.WAITING else BoardState.DONE
            }

        /** 卡片上的结果预览：压成一行、截断。 */
        val resultPreview: String?
            get() = result?.replace(Regex("\\s+"), " ")?.trim()?.let {
                if (it.length <= RESULT_PREVIEW_CHARS) it else it.take(RESULT_PREVIEW_CHARS) + "…"
            }?.ifEmpty { null }
    }

    fun statusOf(wire: String): Status = when (wire.lowercase()) {
        "pending" -> Status.PENDING
        "running" -> Status.RUNNING
        "done" -> Status.DONE
        "failed" -> Status.FAILED
        "cancelled" -> Status.CANCELLED
        "timeout" -> Status.TIMEOUT
        else -> Status.UNKNOWN
    }

    /**
     * 拼卡。目前只在新派活时记一条 grant（续派不继承写入授权，也不再记）；
     * 万一同一任务有多条，取**最后一条**，以最新授权为准。
     */
    fun cards(tasks: List<AgentTaskEntity>, grants: List<AgentEventEntity>): List<Card> {
        // 同一种事件多条时取最后一条；先按任务 id 找，找不到再按同一次派活（续跑）的 correlationId 找。
        fun lastOf(type: String): Pair<Map<String, AgentEventEntity>, Map<String, AgentEventEntity>> {
            val sorted = grants.filter { it.type == type }.sortedBy { it.createdAt }
            return sorted.associateBy { it.taskId } to sorted.filter { it.correlationId != null }.associateBy { it.correlationId!! }
        }
        val (grantByTask, grantByCorr) = lastOf(EVENT_GRANT)
        val (noteByTask, noteByCorr) = lastOf(EVENT_COLLAB_NOTE)
        val userNotes = grants.filter { it.type == EVENT_USER_NOTE }
        // [T-subagent-tool-request] 中途批的工具 / 目录，加到派活时给的后面。
        val midRunGrants = grants.filter { it.type == ToolGrantHub.EVENT_TOOL_GRANT }.sortedBy { it.createdAt }
        return tasks
            .sortedByDescending { it.createdAt }
            .map { t ->
                val grantJson = (grantByTask[t.id] ?: grantByCorr[t.correlationId])?.payloadJson
                val g = grantJson?.let { parseGrant(it) }
                val note = (noteByTask[t.id] ?: noteByCorr[t.correlationId])?.payloadJson?.let { parseNote(it) }
                val extraEvents = midRunGrants.filter { it.taskId == t.id || it.correlationId == t.correlationId }
                val extra = extraEvents
                    .mapNotNull { e -> e.payloadJson?.let { json -> parseGrant(json)?.let { (_, paths) -> parseGrantTools(json) to paths } } }
                // [T-collab-tool-edit] 按时间先后叠：先开的、后关的（用户在卡片上手动关的记在 revoked 里）。
                var tools = grantJson?.let { parseGrantTools(it) }.orEmpty()
                extraEvents.forEach { e ->
                    val json = e.payloadJson ?: return@forEach
                    val revoked = parseList(json, "revoked").toSet()
                    tools = (tools + parseGrantTools(json)).distinct().filter { it !in revoked }
                }
                Card(
                    taskId = t.id,
                    correlationId = t.correlationId,
                    agentName = t.agentName?.ifBlank { null },
                    title = t.title,
                    status = statusOf(t.state),
                    claimPaths = g?.first.orEmpty(),
                    writePaths = (g?.second.orEmpty() + extra.flatMap { it.second }).distinct(),
                    grantKnown = g != null,
                    result = (t.lastError ?: t.resultText)?.ifBlank { null },
                    createdAt = t.createdAt,
                    finishedAt = t.finishedAt,
                    runSessionId = t.runSessionId,
                    parentSessionId = t.parentSessionId,
                    tools = tools,
                    summary = note?.first,
                    waitingOnUser = note?.second ?: false,
                    userNoteCount = userNotes.count { it.taskId == t.id || it.correlationId == t.correlationId },
                )
            }
    }

    /**
     * [T-collab-feed] 同一次派活续跑过会有多行：协作动态每件活只放一张卡，取最新那行。
     */
    fun latestPerTask(cards: List<Card>): List<Card> =
        cards.groupBy { it.correlationId }.values
            .map { g -> g.maxByOrNull { it.createdAt }!! }
            .sortedByDescending { it.createdAt }

    /** [T-subagent-tools-grant] grant 负载里的工具清单；老记录没有这一项 = 空。 */
    fun parseGrantTools(json: String): List<String> = runCatching {
        val arr = JSONObject(json).optJSONArray("tools") ?: return@runCatching emptyList<String>()
        (0 until arr.length()).mapNotNull { arr.optString(it).trim().ifEmpty { null } }
    }.getOrDefault(emptyList())

    /** [T-collab-tool-edit] 负载里某个字符串数组；没有或坏 JSON = 空。 */
    fun parseList(json: String, key: String): List<String> = runCatching {
        val arr = JSONObject(json).optJSONArray(key) ?: return@runCatching emptyList<String>()
        (0 until arr.length()).mapNotNull { arr.optString(it).trim().ifEmpty { null } }
    }.getOrDefault(emptyList())

    /** [T-collab-feed] 摘要负载 → (一句话, 是否等用户)。坏 JSON 当没有。 */
    fun parseNote(json: String): Pair<String?, Boolean>? = runCatching {
        val o = JSONObject(json)
        o.optString("summary", "").trim().ifEmpty { null } to o.optBoolean("waiting_on_user", false)
    }.getOrNull()

    /** [T-assistant-carry-over] 只回看这么多天：太久的失败不该天天来提醒。 */
    const val CARRY_OVER_DAYS = 7

    /**
     * [T-assistant-carry-over] 助理跨天接续：**今天之前**派出、到现在还没做完的活。
     *
     * 「没做完」= 失败 / 超时（App 被杀后冷启动会把在跑的任务记成失败，原因
     * `interrupted by process restart`），或者今天之前就开始、至今仍显示等待/进行中。
     * 取消的不算——那是助理或用户有意收掉的。
     *
     * 同一次派活续跑过会有多行：按 [Card.correlationId] 只看**最新**那行，
     * 最新那次做完了就不算没做完，免得已经接上的活还挂在提醒里。
     *
     * @param startOfToday 今天零点的毫秒时间（调用方按本地时区算好传进来，这里不碰时区）。
     */
    fun carryOver(cards: List<Card>, startOfToday: Long): List<Card> {
        val since = startOfToday - CARRY_OVER_DAYS * 24L * 60 * 60 * 1000
        return cards
            .groupBy { it.correlationId }
            .values
            .map { group -> group.maxByOrNull { it.createdAt }!! }
            .filter { it.createdAt in since until startOfToday }
            .filter {
                when (it.status) {
                    Status.FAILED, Status.TIMEOUT, Status.PENDING, Status.RUNNING -> true
                    Status.DONE, Status.CANCELLED, Status.UNKNOWN -> false
                }
            }
            .sortedByDescending { it.createdAt }
    }

    /** 解析 grant 负载；坏 JSON 当作没有记录（返回 null），不猜。 */
    fun parseGrant(json: String): Pair<List<String>, List<String>>? = runCatching {
        val o = JSONObject(json)
        fun list(key: String): List<String> {
            val arr = o.optJSONArray(key) ?: return emptyList()
            return (0 until arr.length()).mapNotNull { arr.optString(it).trim().ifEmpty { null } }
        }
        list("claim") to list("write_paths")
    }.getOrNull()
}
