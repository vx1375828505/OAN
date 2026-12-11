package com.ai.assistance.quro.tools

import com.ai.assistance.quro.agent.runtime.ToolGrantHub
import com.ai.assistance.quro.data.model.AgentToolDefinition
import com.ai.assistance.quro.data.model.AgentToolParam
import org.json.JSONObject

/**
 * [T-subagent-tool-request] `request_tools`：子代理中途缺工具或缺写入权限时，向总管申请。
 *
 * 只给子代理。申请送到总管那段对话，总管批了用 `subagent_task action=steer` 带 `tools` /
 * `write_paths` 给它开；联网的工具和写新目录要先问过用户。整个过程记进协作动态。
 * 申请不会阻塞：子代理接着做能做的，开了以后下一轮就能用。
 */
object NovelToolRequestTool {

    const val NAME = "request_tools"

    fun definition(): AgentToolDefinition = AgentToolDefinition(
        name = NAME,
        description = "Ask the lead agent that delegated your task for a TOOL or WRITE ACCESS you were not given. " +
            "Tools are skills (by id), MCP servers (by id) or \"browser\"; everything not given to you is off. " +
            "Use it only when the task really cannot be done well without it, and say why in one sentence. " +
            "The request goes to the lead and is shown to the user in the Team activity board. It does not block: " +
            "keep doing what you can. If the lead grants it, a message from the lead tells you, and the tool works " +
            "from your next turn. Network tools (browser, MCP servers) and write access need the user's OK, so they " +
            "may take longer or be refused. If you cannot go on without it, finish with what you have and list what " +
            "was missing under open questions.",
        parameters = mapOf(
            "tool_title" to AgentToolParam("string", "A concise 5-10 word summary shown to the user. Use the user's language."),
            "tools" to AgentToolParam("string", "Comma-separated tool ids you need (skill id, MCP server id, or \"browser\"). Omit if you only need write access."),
            "write_paths" to AgentToolParam("string", "Comma-separated absolute folders under /var/minis/mounts/ you need to write to. Omit if you only need tools."),
            "reason" to AgentToolParam("string", "One sentence: what you need it for. Written for the user to read."),
        ),
        required = listOf("tool_title", "reason"),
        propertyOrdering = listOf("tool_title", "tools", "write_paths", "reason"),
    )

    /** 解析参数；什么都没要返回 null。 */
    fun parse(argsJson: String): ToolGrantHub.Request? {
        val o = runCatching { JSONObject(argsJson) }.getOrElse { return null }
        val tools = ToolGrantHub.parseNames(o.optString("tools", ""))
        val paths = ToolGrantHub.parseWritePaths(o.optString("write_paths", ""))
        if (tools.isEmpty() && paths.isEmpty()) return null
        return ToolGrantHub.Request(tools, paths, o.optString("reason", "").trim().replace(Regex("\\s+"), " ").take(200))
    }
}
