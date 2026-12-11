package com.ai.assistance.quro.agent.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * [T-mcp-subagent-gate] 关掉的 MCP 在子代理命令行那一头也要拦住。
 *
 * 门是一张"受管子会话 + 现查名单"：主对话不带环境变量（null = 没这道门），
 * 受管会话带 `MINIS_MCP_ALLOWED`，空名单也是明确的"一个都不许"。
 */
class McpSessionGateTest {

    @Test
    fun `unmanaged session carries no gate variable`() {
        assertNull(McpSessionGate.envFor("not-managed"))
    }

    @Test
    fun `managed session gets the allowed-list variable`() {
        McpSessionGate.resolver = { listOf("a", "b", "c") }
        McpSessionGate.manage("s1")
        val (k, v) = McpSessionGate.envFor("s1")!!
        assertEquals("MINIS_MCP_ALLOWED", k)
        assertEquals("a,b,c", v)
        McpSessionGate.unmanage("s1")
    }

    @Test
    fun `empty allowed list still means nothing is allowed`() {
        McpSessionGate.resolver = { emptyList() }
        McpSessionGate.manage("s2")
        val (k, v) = McpSessionGate.envFor("s2")!!
        assertEquals("MINIS_MCP_ALLOWED", k)
        assertEquals("", v)
        McpSessionGate.unmanage("s2")
    }

    @Test
    fun `unmanage removes the gate again`() {
        McpSessionGate.resolver = { listOf("a") }
        McpSessionGate.manage("s3")
        McpSessionGate.unmanage("s3")
        assertNull(McpSessionGate.envFor("s3"))
    }
}