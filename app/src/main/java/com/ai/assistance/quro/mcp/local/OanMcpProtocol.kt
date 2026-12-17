package com.ai.assistance.quro.mcp.local

import com.ai.assistance.quro.data.model.AgentToolDefinition
import org.json.JSONArray
import org.json.JSONObject

/**
 * [T-novel-graph-ai] 本机 MCP 服务的协议层（纯函数，JVM 可单测）。
 *
 * 只实现 MCP 工具服务要的那几个方法：initialize、notifications/…、ping、tools/list、tools/call。
 * 工具描述直接取应用内工具的 [AgentToolDefinition]——应用内 AI 和 MCP 客户端看到的是同一份说明、
 * 同一个参数结构，调的也是同一个执行函数，不会两边各写一套然后对不上。
 */
object OanMcpProtocol {

    const val SERVER_NAME = "oan"
    const val PROTOCOL_VERSION = "2025-06-18"
    private val SUPPORTED_VERSIONS = setOf("2025-06-18", "2025-03-26", "2024-11-05")

    /** 一个对外暴露的工具：说明 + 执行（返回文字和是否成功）。 */
    class Tool(
        val definition: AgentToolDefinition,
        val run: (argsJson: String) -> Pair<String, Boolean>,
    )

    /**
     * 处理一个 HTTP POST 体。返回要写回的 JSON；纯通知（没有 id）返回 null（HTTP 回 202）。
     * 批量请求（数组）逐个处理，全是通知时同样返回 null。
     */
    fun handle(body: String, tools: List<Tool>, serverVersion: String = "1"): String? {
        val trimmed = body.trim()
        if (trimmed.startsWith("[")) {
            val arr = runCatching { JSONArray(trimmed) }.getOrNull()
                ?: return error(null, -32700, "Parse error").toString()
            val out = JSONArray()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i)
                val r = if (o == null) error(null, -32600, "Invalid Request") else handleOne(o, tools, serverVersion)
                if (r != null) out.put(r)
            }
            return if (out.length() == 0) null else out.toString()
        }
        val req = runCatching { JSONObject(trimmed) }.getOrNull()
            ?: return error(null, -32700, "Parse error").toString()
        return handleOne(req, tools, serverVersion)?.toString()
    }

    private fun handleOne(req: JSONObject, tools: List<Tool>, serverVersion: String): JSONObject? {
        val hasId = req.has("id") && !req.isNull("id")
        val id: Any? = if (hasId) req.get("id") else null
        val method = req.optString("method")
        if (method.isEmpty()) {
            // 客户端回给我们的 response（我们从不发请求），忽略。
            return if (hasId && (req.has("result") || req.has("error"))) null else error(id, -32600, "Invalid Request")
        }
        if (!hasId) return null // 通知：initialized / cancelled / … 都不需要回
        val params = req.optJSONObject("params") ?: JSONObject()
        return when (method) {
            "initialize" -> {
                val asked = params.optString("protocolVersion")
                val version = if (asked in SUPPORTED_VERSIONS) asked else PROTOCOL_VERSION
                result(
                    id,
                    JSONObject()
                        .put("protocolVersion", version)
                        .put("capabilities", JSONObject().put("tools", JSONObject().put("listChanged", false)))
                        .put("serverInfo", JSONObject().put("name", SERVER_NAME).put("version", serverVersion))
                        .put(
                            "instructions",
                            "OAN 写作软件的本机工具。novel_relation_graph：读写书里的人物关系图（人物、关系、依据章节），" +
                                "写进去的内容会立刻显示在软件的关系图页面上。",
                        ),
                )
            }
            "ping" -> result(id, JSONObject())
            "tools/list" -> {
                val arr = JSONArray()
                tools.forEach { arr.put(toolJson(it.definition)) }
                result(id, JSONObject().put("tools", arr))
            }
            "tools/call" -> {
                val name = params.optString("name")
                val tool = tools.firstOrNull { it.definition.name == name }
                    ?: return error(id, -32602, "Unknown tool: $name")
                val args = params.optJSONObject("arguments") ?: JSONObject()
                val (text, ok) = runCatching { tool.run(args.toString()) }
                    .getOrElse { e -> (e.message ?: e.javaClass.simpleName) to false }
                result(
                    id,
                    JSONObject()
                        .put("content", JSONArray().put(JSONObject().put("type", "text").put("text", text)))
                        .put("isError", !ok),
                )
            }
            "resources/list" -> result(id, JSONObject().put("resources", JSONArray()))
            "prompts/list" -> result(id, JSONObject().put("prompts", JSONArray()))
            else -> error(id, -32601, "Method not found: $method")
        }
    }

    /** MCP 的工具描述：name / description / inputSchema（标准 JSON Schema，和发给 Claude 的那份一样）。 */
    fun toolJson(def: AgentToolDefinition): JSONObject {
        val anthropic = def.toAnthropicJson()
        return JSONObject()
            .put("name", def.name)
            .put("description", def.description)
            .put("inputSchema", anthropic.optJSONObject("input_schema") ?: JSONObject().put("type", "object"))
    }

    private fun result(id: Any?, result: JSONObject): JSONObject =
        JSONObject().put("jsonrpc", "2.0").put("id", id ?: JSONObject.NULL).put("result", result)

    private fun error(id: Any?, code: Int, message: String): JSONObject =
        JSONObject().put("jsonrpc", "2.0").put("id", id ?: JSONObject.NULL)
            .put("error", JSONObject().put("code", code).put("message", message))

    /** Bearer token 的等长比较（不因比较时间泄露 token）。 */
    fun tokenMatches(header: String?, expected: String): Boolean {
        if (expected.isEmpty() || header == null) return false
        val provided = header.trim().removePrefix("Bearer").removePrefix("bearer").trim()
        if (provided.length != expected.length) return false
        var diff = 0
        for (i in expected.indices) diff = diff or (provided[i].code xor expected[i].code)
        return diff == 0
    }
}
