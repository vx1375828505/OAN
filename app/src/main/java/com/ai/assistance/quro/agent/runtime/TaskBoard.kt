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
        /** [T-subagent-acceptance] 验收点：总管派活时写的「怎样算做完」；没写过为空。 */
        val acceptance: List<String> = emptyList(),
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
        // [T-resume-keeps-tools] 事件归哪件活：只认事件的 taskId——是这一行，或同一次派活（续跑）的另一行。
        // 不能按事件的 correlationId 认：那是「整段对话」的线索号，同一段对话派出的几件活共用一个，
        // 按它认会把别的活的授权、留言、工具算到这张卡上。
        val keyOf = tasks.associate { it.id to delegationKey(it) }
        fun mine(e: AgentEventEntity, t: AgentTaskEntity): Boolean =
            e.taskId == t.id || (keyOf[e.taskId] != null && keyOf[e.taskId] == delegationKey(t))
        // 同一种事件多条时取最后一条；这一行自己有就用自己的，没有再用同一次派活里最新的。
        fun lastOf(type: String, t: AgentTaskEntity): AgentEventEntity? {
            val sorted = grants.filter { it.type == type && mine(it, t) }.sortedBy { it.createdAt }
            return sorted.lastOrNull { it.taskId == t.id } ?: sorted.lastOrNull()
        }
        val userNotes = grants.filter { it.type == EVENT_USER_NOTE }
        // [T-subagent-tool-request] 中途批的工具 / 目录，加到派活时给的后面。
        val midRunGrants = grants.filter { it.type == ToolGrantHub.EVENT_TOOL_GRANT }.sortedBy { it.createdAt }
        return tasks
            .sortedByDescending { it.createdAt }
            .map { t ->
                val grantJson = lastOf(EVENT_GRANT, t)?.payloadJson
                val g = grantJson?.let { parseGrant(it) }
                val note = lastOf(EVENT_COLLAB_NOTE, t)?.payloadJson?.let { parseNote(it) }
                val extraEvents = midRunGrants.filter { mine(it, t) }
                val extra = extraEvents
                    .mapNotNull { e -> e.payloadJson?.let { json -> parseGrant(json)?.let { (_, paths) -> parseGrantTools(json) to paths } } }
                val tools = foldTools(grantJson, extraEvents)
                Card(
                    taskId = t.id,
                    correlationId = delegationKey(t),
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
                    userNoteCount = userNotes.count { mine(it, t) },
                    acceptance = grantJson?.let { parseList(it, "acceptance") }.orEmpty(),
                )
            }
    }

    /**
     * [T-resume-keeps-tools] 「同一次派活」的号：派活那次工具调用的 id（续跑沿用同一个）；
     * 没有父工具调用的（定时任务等）用这一行自己的 correlationId。
     */
    fun delegationKey(t: AgentTaskEntity): String = t.parentToolUseId ?: t.correlationId

    /**
     * [T-collab-tool-edit] 工具清单：派活时给的，再按时间先后叠上中途开的、减去用户手动关的（revoked）。
     */
    fun foldTools(grantJson: String?, toolGrantEvents: List<AgentEventEntity>): List<String> {
        var tools = grantJson?.let { parseGrantTools(it) }.orEmpty()
        toolGrantEvents.sortedBy { it.createdAt }.forEach { e ->
            val json = e.payloadJson ?: return@forEach
            val revoked = parseList(json, "revoked").toSet()
            tools = (tools + parseGrantTools(json)).distinct().filter { it !in revoked }
        }
        return tools
    }

    /**
     * [T-resume-keeps-tools] 续跑时要恢复的工具清单：这次派活（[events] 只含它的各行）最初给的 + 中途增减。
     * 没有派活授权记录（功能上线前的老活）返回 null = 按老规矩不额外收。
     */
    fun grantedToolsForResume(events: List<AgentEventEntity>): List<String>? {
        val grant = events.filter { it.type == EVENT_GRANT }.maxByOrNull { it.createdAt } ?: return null
        val json = grant.payloadJson ?: return null
        if (parseGrant(json) == null) return null
        return foldTools(json, events.filter { it.type == ToolGrantHub.EVENT_TOOL_GRANT })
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
