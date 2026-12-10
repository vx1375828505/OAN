package com.ai.assistance.quro.agent.runtime

import android.content.Context
import com.ai.assistance.quro.MinisApp
import com.ai.assistance.quro.agent.jobs.AgentJobRegistry
import com.ai.assistance.quro.agent.jobs.HelperRunner
import com.ai.assistance.quro.data.db.AppDatabase
import com.ai.assistance.quro.tools.AgentToolSwitch
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

/**
 * [T-collab-tool-edit] 协作动态卡片上，用户自己给一个**正在干活**的子代理加减工具（简单版）。
 *
 * - 只管「工具」：技能、MCP 服务器、浏览器。写入目录不在这里改——能改能删文件，仍走总管 + 对话里问你。
 * - 用户自己点的，就是用户的意思，不再走「联网工具要先问用户」那道门。
 * - 改完：子会话开关立刻改（[ToolGrantHub] 的钩子，在 ChatViewModel 里）；记一条
 *   [ToolGrantHub.EVENT_TOOL_GRANT]（负载 `by=user`，开的在 `tools`、关的在 `revoked`），卡片和时间线据此显示；
 *   给子代理发一句话说清楚；总管下次回话时也会看到（[CollabInbox]）。
 * - 子代理已经做完 / 不在跑：改不了，卡片上不给按钮。
 */
object CollabToolEdit {

    enum class Kind { SKILL, MCP, BROWSER }

    data class Option(val id: String, val label: String, val kind: Kind)

    /** 这件活现在能不能改（子代理在跑，开关线接着）。 */
    fun canEdit(jobId: String): Boolean =
        AgentJobRegistry.job(jobId)?.isActive == true && ToolGrantHub.canEdit(jobId)

    /** 可选的工具：已安装的技能、已添加的 MCP 服务器、浏览器（设置里没关的话）。 */
    fun options(context: Context): List<Option> {
        val app = context.applicationContext as? MinisApp
        val skills = runCatching { app?.skillRepository?.skills?.value.orEmpty() }.getOrDefault(emptyList())
            .map { Option(it.id, it.name.ifBlank { it.id }, Kind.SKILL) }
            .sortedBy { it.label }
        val mcps = runCatching { app?.mcpRepository?.servers?.value.orEmpty() }.getOrDefault(emptyList())
            .map { Option(it.id, it.note?.takeIf { n -> n.isNotBlank() } ?: it.id, Kind.MCP) }
            .sortedBy { it.label }
        val browser = if (AgentToolSwitch.BROWSER.isEnabled(context)) {
            listOf(Option(HelperRunner.BROWSER_TOOL_GRANT, HelperRunner.BROWSER_TOOL_GRANT, Kind.BROWSER))
        } else {
            emptyList()
        }
        return skills + mcps + browser
    }

    /**
     * 照用户勾选的改。返回 false = 子代理已经不在跑，什么都没改。
     * 在后台协程里调（要写数据库）。
     */
    suspend fun apply(context: Context, card: TaskBoard.Card, wanted: List<String>): Boolean {
        val jobId = card.taskId
        if (!canEdit(jobId)) return false
        val (added, removed) = ToolGrantHub.diff(card.tools, wanted)
        if (added.isEmpty() && removed.isEmpty()) return true
        if (added.isNotEmpty() && !ToolGrantHub.grant(jobId, added, emptyList())) return false
        if (removed.isNotEmpty() && !ToolGrantHub.revoke(jobId, removed)) return false
        val app = context.applicationContext
        AppDatabase.getInstance(app).agentRuntimeDao().insertEvent(
            AgentEventEntity(
                id = UUID.randomUUID().toString(),
                taskId = card.taskId,
                correlationId = card.correlationId,
                type = ToolGrantHub.EVENT_TOOL_GRANT,
                payloadJson = payload(added, removed),
                createdAt = System.currentTimeMillis(),
            ),
        )
        AgentJobRegistry.steer(jobId, ToolGrantHub.userEditNotice(added, removed))
        card.parentSessionId?.let { CollabInbox.refresh(app, it) }
        return true
    }

    fun payload(added: List<String>, removed: List<String>): String =
        JSONObject()
            .put("tools", JSONArray(added))
            .put("revoked", JSONArray(removed))
            .put("by", CollabLog.BY_USER)
            .toString()
}
