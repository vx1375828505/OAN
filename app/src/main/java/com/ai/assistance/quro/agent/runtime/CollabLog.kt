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

    data class Line(val speaker: Speaker, val text: String, val at: Long)

    /** 子会话里的一条消息：只要角色、parts JSON 和时间。 */
    data class Msg(val role: String, val partsJson: String, val createdAt: Long)

    /** 每条原话最多显示多少字；再长的点「看完整过程」。 */
    const val MAX_CHARS = 1500

    fun exchange(messages: List<Msg>, events: List<AgentEventEntity> = emptyList()): List<Line> {
        val fromChat = messages.mapNotNull { m ->
            val speaker = when (m.role) {
                "user" -> Speaker.SUPERVISOR
                "assistant" -> Speaker.AGENT
                else -> return@mapNotNull null
            }
            val text = textOf(m.partsJson).trim()
            if (text.isEmpty() || isAppInjected(text)) return@mapNotNull null
            Line(speaker, clip(text), m.createdAt)
        }
        val notes = events.filter { it.type == TaskBoard.EVENT_USER_NOTE }.mapNotNull { e ->
            val t = runCatching { JSONObject(e.payloadJson ?: "{}").optString("text", "") }.getOrDefault("").trim()
            if (t.isEmpty()) null else Line(Speaker.USER, clip(t), e.createdAt)
        }
        return (fromChat + notes).sortedBy { it.at }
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

    /** 软件自己加的提醒：整条包在 system-reminder 里。 */
    internal fun isAppInjected(text: String): Boolean = text.startsWith("<system-reminder>")

    private fun clip(t: String): String = if (t.length <= MAX_CHARS) t else t.take(MAX_CHARS) + "…"
}
