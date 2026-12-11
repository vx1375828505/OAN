package com.ai.assistance.quro.agent.runtime

import org.json.JSONArray
import org.json.JSONObject

/**
 * [T-collab-feed] 协作动态「点开卡片看原话往来」的数据层（纯函数，单测直接喂数据）。
 *
 * ## 原话从哪来（系统自动记录，不靠 AI 自己写）
 * 子代理跑在一个隐藏的子会话里，这个子会话本来就按普通聊天一样落库：
 * - **用户角色**的消息 = 交给子代理的话：第一条是总管派活时写的任务书，
 *   之后是总管中途追加的纠偏（steer）；
 * - **助手角色**的文字 = 子代理说的话，最后一条就是它交回去的结果。
 * 软件自己塞进去的提醒（`<system-reminder>…` 开头）不算原话，滤掉；工具调用只是过程，不列，
 * 要看过程走「看完整过程」。
 *
 * 用户在卡片上的留言（事件 [TaskBoard.EVENT_USER_NOTE]）按时间插进同一条时间线。
 */
object CollabLog {

    enum class Speaker { SUPERVISOR, AGENT, USER }

    /** [T-subagent-tool-request] 普通的话 / 子代理申请工具 / 总管批了工具。 */
    enum class Kind { TEXT, TOOL_REQUEST, TOOL_GRANT, /** [T-collab-tool-edit] 用户在卡片上关掉的 */ TOOL_REVOKE }

    data class Line(
        val speaker: Speaker,
        val text: String,
        val at: Long,
        val kind: Kind = Kind.TEXT,
        /** 申请 / 批准的工具和目录（[Kind.TEXT] 时为空）。 */
        val items: List<String> = emptyList(),
    )

    /** 子会话里的一条消息：只要角色、parts JSON 和时间。 */
    data class Msg(val role: String, val partsJson: String, val createdAt: Long)

    /** 总管中途纠偏落库时软件加的前缀（ChatViewModel 投递 steer 时写的），给人看时去掉。 */
    const val STEER_PREFIX = "[Course correction from the delegating agent] "

    /** [T-subagent-tool-request] 批准工具时自动发给子代理的那句话；时间线上已有「开了工具」一行，不重复列。 */
    const val GRANT_NOTICE_PREFIX = "The lead granted what you asked for:"

    /** [T-collab-tool-edit] 工具开关事件负载里 `by` 的值：用户在卡片上手动改的。 */
    const val BY_USER = "user"

    /** 每条原话最多显示多少字；再长的点「看完整过程」。 */
    const val MAX_CHARS = 1500

    fun exchange(messages: List<Msg>, events: List<AgentEventEntity> = emptyList()): List<Line> {
        val fromChat = messages.mapNotNull { m ->
            val speaker = when (m.role) {
                "user" -> Speaker.SUPERVISOR
                "assistant" -> Speaker.AGENT
                else -> return@mapNotNull null
            }
            val raw = textOf(m.partsJson).trim()
            if (raw.isEmpty() || isAppInjected(raw)) return@mapNotNull null
            val text = if (speaker == Speaker.SUPERVISOR) forPeople(raw) else raw
            if (text.isEmpty()) return@mapNotNull null
            Line(speaker, clip(text), m.createdAt)
        }
        val notes = events.filter { it.type == TaskBoard.EVENT_USER_NOTE }.mapNotNull { e ->
            val t = runCatching { JSONObject(e.payloadJson ?: "{}").optString("text", "") }.getOrDefault("").trim()
            if (t.isEmpty()) null else Line(Speaker.USER, clip(t), e.createdAt)
        }
        // [T-subagent-tool-request] 申请（子代理说的，text = 理由）与批准（总管做的）。
        // [T-collab-tool-edit] 用户在卡片上手动改的（负载 by=user）记在「你」名下，关掉的单独一行。
        val grants = events.filter { it.type == ToolGrantHub.EVENT_TOOL_REQUEST || it.type == ToolGrantHub.EVENT_TOOL_GRANT }
            .flatMap { e ->
                val o = runCatching { JSONObject(e.payloadJson ?: "{}") }.getOrNull() ?: return@flatMap emptyList()
                fun list(key: String) = o.optJSONArray(key)?.let { a -> (0 until a.length()).mapNotNull { a.optString(it).trim().ifEmpty { null } } }.orEmpty()
                val items = list("tools") + list("write_paths")
                if (e.type == ToolGrantHub.EVENT_TOOL_REQUEST) {
                    if (items.isEmpty()) emptyList()
                    else listOf(Line(Speaker.AGENT, o.optString("reason", "").trim(), e.createdAt, Kind.TOOL_REQUEST, items))
                } else {
                    val who = if (o.optString("by") == BY_USER) Speaker.USER else Speaker.SUPERVISOR
                    val revoked = list("revoked")
                    listOfNotNull(
                        if (items.isEmpty()) null else Line(who, "", e.createdAt, Kind.TOOL_GRANT, items),
                        if (revoked.isEmpty()) null else Line(who, "", e.createdAt, Kind.TOOL_REVOKE, revoked),
                    )
                }
            }
        return (fromChat + notes + grants).sortedBy { it.at }
    }

    /** parts JSON 里所有 `type=text` 的 `value` 连起来；解析不了返回空串（这一条就不列）。 */
    internal fun textOf(partsJson: String): String = runCatching {
        val arr = JSONArray(partsJson)
        buildString {
            for (i in 0 until arr.length()) {
                val p = arr.optJSONObject(i) ?: continue
                if (p.optString("type") != "text") continue
                val v = p.optString("value", "")
                if (v.isBlank()) continue
                if (isNotEmpty()) append("\n")
                append(v)
            }
        }
    }.getOrDefault("")

    /** 总管的话给人看：去掉纠偏前缀，去掉自动发的「已开工具」那句（时间线上另有一行）。 */
    internal fun forPeople(text: String): String = text.lines()
        .map { it.removePrefix(STEER_PREFIX) }
        .filterNot {
            it.startsWith(GRANT_NOTICE_PREFIX) || it.startsWith("It is available from now on") ||
                it.startsWith(ToolGrantHub.USER_EDIT_NOTICE_PREFIX)
        }
        .joinToString("\n")
        .trim()

    /** 软件自己加的提醒：整条包在 system-reminder 里。 */
    internal fun isAppInjected(text: String): Boolean = text.startsWith("<system-reminder>")

    private fun clip(t: String): String = if (t.length <= MAX_CHARS) t else t.take(MAX_CHARS) + "…"
}
