package com.ai.assistance.quro.mcp.local

import com.ai.assistance.quro.data.model.AgentToolDefinition
import com.ai.assistance.quro.data.model.AgentToolParam
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** [T-novel-graph-ai] 本机 MCP：握手、列工具、调工具、通知不回、出错码、token 比较。 */
class OanMcpProtocolTest {

    private var lastArgs = ""
    private val tool = OanMcpProtocol.Tool(
        AgentToolDefinition(
            name = "novel_relation_graph",
            description = "读写关系图",
            parameters = mapOf("action" to AgentToolParam(type = "string", description = "做什么")),
            required = listOf("action"),
        ),
    ) { args ->
        lastArgs = args
        if (JSONObject(args).optString("action") == "boom") error("坏了") else "好了" to true
    }

    private fun call(body: String): JSONObject = JSONObject(OanMcpProtocol.handle(body, listOf(tool))!!)

    @Test
    fun `initialize answers with a supported protocol version`() {
        val r = call("""{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-03-26"}}""")
        val res = r.getJSONObject("result")
        assertEquals("2025-03-26", res.getString("protocolVersion"))
        assertEquals("oan", res.getJSONObject("serverInfo").getString("name"))
        assertTrue(res.getJSONObject("capabilities").has("tools"))

        val unknown = call("""{"jsonrpc":"2.0","id":2,"method":"initialize","params":{"protocolVersion":"1999-01-01"}}""")
        assertEquals(OanMcpProtocol.PROTOCOL_VERSION, unknown.getJSONObject("result").getString("protocolVersion"))
    }

    @Test
    fun `tools list carries a json schema`() {
        val r = call("""{"jsonrpc":"2.0","id":"a","method":"tools/list"}""")
        val t = r.getJSONObject("result").getJSONArray("tools").getJSONObject(0)
        assertEquals("novel_relation_graph", t.getString("name"))
        val schema = t.getJSONObject("inputSchema")
        assertEquals("object", schema.getString("type"))
        assertTrue(schema.getJSONObject("properties").has("action"))
        assertEquals("a", r.getString("id"))
    }

    @Test
    fun `tools call runs the tool and reports errors as isError`() {
        val ok = call("""{"jsonrpc":"2.0","id":3,"method":"tools/call","params":{"name":"novel_relation_graph","arguments":{"action":"read"}}}""")
        val res = ok.getJSONObject("result")
        assertFalse(res.getBoolean("isError"))
        assertEquals("好了", res.getJSONArray("content").getJSONObject(0).getString("text"))
        assertEquals("read", JSONObject(lastArgs).getString("action"))

        val bad = call("""{"jsonrpc":"2.0","id":4,"method":"tools/call","params":{"name":"novel_relation_graph","arguments":{"action":"boom"}}}""")
        assertTrue(bad.getJSONObject("result").getBoolean("isError"))

        val missing = call("""{"jsonrpc":"2.0","id":5,"method":"tools/call","params":{"name":"nope"}}""")
        assertEquals(-32602, missing.getJSONObject("error").getInt("code"))
    }

    @Test
    fun `notifications get no reply and unknown methods an error`() {
        assertNull(OanMcpProtocol.handle("""{"jsonrpc":"2.0","method":"notifications/initialized"}""", listOf(tool)))
        val r = call("""{"jsonrpc":"2.0","id":6,"method":"sampling/createMessage"}""")
        assertEquals(-32601, r.getJSONObject("error").getInt("code"))
        val parse = call("{not json")
        assertEquals(-32700, parse.getJSONObject("error").getInt("code"))
    }

    @Test
    fun `batches answer every request and skip notifications`() {
        val out = OanMcpProtocol.handle(
            """[{"jsonrpc":"2.0","id":1,"method":"ping"},{"jsonrpc":"2.0","method":"notifications/initialized"},{"jsonrpc":"2.0","id":2,"method":"tools/list"}]""",
            listOf(tool),
        )!!
        assertEquals(2, JSONArray(out).length())
        assertNull(OanMcpProtocol.handle("""[{"jsonrpc":"2.0","method":"notifications/initialized"}]""", listOf(tool)))
    }

    @Test
    fun `token compare`() {
        assertTrue(OanMcpProtocol.tokenMatches("Bearer abc123", "abc123"))
        assertFalse(OanMcpProtocol.tokenMatches("Bearer abc124", "abc123"))
        assertFalse(OanMcpProtocol.tokenMatches("Bearer abc", "abc123"))
        assertFalse(OanMcpProtocol.tokenMatches(null, "abc123"))
        assertFalse(OanMcpProtocol.tokenMatches("Bearer ", ""))
    }
}
