package com.ai.assistance.quro.agent.runtime

import android.content.Context
import com.ai.assistance.quro.data.db.AppDatabase
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * [T-collab-feed] 用户在协作动态卡片上的留言，怎么送到总管手里。
 *
 * 留言记在事件表里（[TaskBoard.EVENT_USER_NOTE]）。总管那段对话下次拼系统提示时，
 * 把「还没回应的留言」放进去；总管用 `collab_note` 给那件活补一句摘要，就算回应过了
 * （留言早于最新一条摘要 = 已读），不用另记已读状态。
 *
 * 系统提示在主线程上拼，不能碰数据库：这里在后台读好放内存，拼提示只读内存
 * （和 NovelBookRules 同一个做法）。进对话、留言、总管补摘要时各刷新一次。
 */
object CollabInbox {

    private const val LOOKBACK_TASKS = 30

    private val cache = ConcurrentHashMap<String, String>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** 拼系统提示用：只读内存。没有未回应的留言 = null。 */
    fun peek(sessionId: String): String? = cache[sessionId]

    /** 后台重读这段对话派出去的活上的留言。 */
    fun refresh(context: Context, sessionId: String) {
        if (sessionId.isBlank()) return
        val app = context.applicationContext
        scope.launch {
            runCatching {
                val dao = AppDatabase.getInstance(app).agentRuntimeDao()
                val tasks = dao.tasksOfParent(sessionId, LOOKBACK_TASKS)
                val events = if (tasks.isEmpty()) emptyList()
                else dao.eventsOfTypes(listOf(TaskBoard.EVENT_USER_NOTE, TaskBoard.EVENT_COLLAB_NOTE, ToolGrantHub.EVENT_TOOL_GRANT), tasks.map { it.id })
                val block = promptBlock(unread(tasks, events))
                if (block == null) cache.remove(sessionId) else cache[sessionId] = block
            }
        }
    }

    data class Unread(val jobId: String, val title: String, val text: String)

    /**
     * 每件活（按同一次派活合并续跑）：晚于最新一条总管摘要的用户留言。
     */
    fun unread(tasks: List<AgentTaskEntity>, events: List<AgentEventEntity>): List<Unread> {
        // [T-resume-keeps-tools] 按「同一次派活」分组、按事件的 taskId 认（不按整段对话共用的 correlationId）。
        val byDelegation = tasks.groupBy { TaskBoard.delegationKey(it) }
        return byDelegation.values.flatMap { group ->
            val ids = group.map { it.id }.toSet()
            val mine = events.filter { it.taskId in ids }
            val lastAck = mine.filter { it.type == TaskBoard.EVENT_COLLAB_NOTE }.maxOfOrNull { it.createdAt } ?: Long.MIN_VALUE
            val latest = group.maxByOrNull { it.createdAt }!!
            mine.filter { it.createdAt > lastAck && (it.type == TaskBoard.EVENT_USER_NOTE || isUserToolEdit(it)) }
                .sortedBy { it.createdAt }
                .mapNotNull { e ->
                    val t = if (e.type == TaskBoard.EVENT_USER_NOTE) {
                        runCatching { org.json.JSONObject(e.payloadJson ?: "{}").optString("text", "") }
                            .getOrDefault("").trim()
                    } else {
                        userToolEditText(e.payloadJson.orEmpty())
                    }
                    if (t.isEmpty()) null else Unread(latest.id, latest.title, t)
                }
        }
    }

    /** [T-collab-tool-edit] 用户在卡片上手动开关工具的记录（负载 by=user）。 */
    private fun isUserToolEdit(e: AgentEventEntity): Boolean =
        e.type == ToolGrantHub.EVENT_TOOL_GRANT &&
            runCatching { org.json.JSONObject(e.payloadJson ?: "{}").optString("by") }.getOrNull() == CollabLog.BY_USER

    /** [T-collab-tool-edit] 给总管看的一句：用户手动改了哪些工具。 */
    internal fun userToolEditText(json: String): String {
        val added = TaskBoard.parseGrantTools(json)
        val removed = TaskBoard.parseList(json, "revoked")
        if (added.isEmpty() && removed.isEmpty()) return ""
        return buildString {
            append("[The user changed this sub agent's tools by hand]")
            if (added.isNotEmpty()) append(" added: ").append(added.joinToString(", ")).append('.')
            if (removed.isNotEmpty()) append(" removed: ").append(removed.joinToString(", ")).append('.')
            append(" The sub agent was told. Do not grant back what the user removed unless they ask.")
        }
    }

    fun promptBlock(items: List<Unread>): String? {
        if (items.isEmpty()) return null
        return buildString {
            append("<user_notes_on_tasks>\n")
            append("The user left these notes on sub agent tasks in the Team activity board (协作动态) and you have not responded yet. ")
            append("Act on them (steer, re-delegate or answer the user as fits), then record a one-line status with ")
            append("collab_note for that job_id — that marks the note as handled.\n")
            items.forEach { append("- 「").append(it.title).append("」 job_id=").append(it.jobId.take(12)).append(": ").append(it.text).append("\n") }
            append("</user_notes_on_tasks>")
        }
    }
}
