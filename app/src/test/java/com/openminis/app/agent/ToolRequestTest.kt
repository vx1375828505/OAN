package com.openminis.app.agent

import com.ai.assistance.quro.agent.runtime.AgentEventEntity
import com.ai.assistance.quro.agent.runtime.AgentTaskEntity
import com.ai.assistance.quro.agent.runtime.CollabLog
import com.ai.assistance.quro.agent.runtime.TaskBoard
import com.ai.assistance.quro.agent.runtime.ToolGrantHub
import com.ai.assistance.quro.tools.NovelToolRequestTool
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [T-subagent-tool-request] 子代理中途向总管申请工具 / 写入权限：解析、风险判断、
 * 用户批准核对、协作动态里的记录。
 */
class ToolRequestTest {

    private val book = "/var/minis/mounts/小说/我的书"

    @Test
    fun `request parses tools and folders, nothing asked is null`() {
        val r = NovelToolRequestTool.parse(
            """{"tool_title":"t","tools":"browser，novel-writing, browser","write_paths":"$book/05_草稿/, relative/x, /etc","reason":"  要查 明朝 官制 "}""",
        )!!
        assertEquals(listOf("browser", "novel-writing"), r.tools)
        assertEquals(listOf("$book/05_草稿"), r.writePaths)
        assertEquals("要查 明朝 官制", r.reason)
        assertNull(NovelToolRequestTool.parse("""{"tool_title":"t","reason":"x"}"""))
        assertNull(NovelToolRequestTool.parse("not json"))
    }

    @Test
    fun `write paths outside mounts or climbing out are dropped`() {
        assertEquals(
            emptyList<String>(),
            ToolGrantHub.parseWritePaths("/var/minis/mounts/, /var/minis/mounts/a/../.., /var/minis/skills/x, /sdcard"),
        )
    }

    @Test
    fun `browser and mcp are risky, skills are not`() {
        assertEquals(
            listOf("browser", "search-mcp"),
            ToolGrantHub.riskyTools(listOf("novel-writing", "browser", "search-mcp"), setOf("search-mcp")),
        )
    }

    @Test
    fun `risky grants need a user approval naming them`() {
        val approvals = setOf("允许子代理用 browser 查资料吗？", "$book/05_草稿")
        assertEquals(emptyList<String>(), ToolGrantHub.unapproved(listOf("browser"), listOf("$book/05_草稿/第1章"), approvals))
        assertEquals(listOf("search-mcp"), ToolGrantHub.unapproved(listOf("search-mcp"), emptyList(), approvals))
        // 批的是 /我的书，不能顺带放行 /我的书2
        assertEquals(listOf("${book}2/x"), ToolGrantHub.unapproved(emptyList(), listOf("${book}2/x"), setOf(book)))
    }

    @Test
    fun `lead notice says what to do and flags risky items`() {
        val n = ToolGrantHub.leadNotice("job123456789xyz", ToolGrantHub.Request(listOf("browser"), emptyList(), "查官制"), listOf("browser"))
        assertTrue(n.contains("job123456789"))
        assertTrue(n.contains("user_ask"))
        assertTrue(n.contains("查官制"))
        val plain = ToolGrantHub.leadNotice("j", ToolGrantHub.Request(listOf("novel-writing"), emptyList(), ""), emptyList())
        assertFalse(plain.contains("USER's OK"))
    }

    @Test
    fun `grant only reaches a registered running job`() {
        assertFalse(ToolGrantHub.grant("no-such-job", listOf("x"), emptyList()))
        var got: Pair<List<String>, List<String>>? = null
        ToolGrantHub.registerGrantHook("job-a") { t, p -> got = t to p }
        assertTrue(ToolGrantHub.grant("job-a", listOf("novel-writing"), listOf(book)))
        assertEquals(listOf("novel-writing") to listOf(book), got)
        assertNull(ToolGrantHub.request("no-such-child", ToolGrantHub.Request(listOf("x"), emptyList(), "")))
    }

    // ---------------- 协作动态里的记录 ----------------

    private fun task(id: String) = AgentTaskEntity(
        id = id, correlationId = id, title = "任务$id", origin = "tool", triggerKind = "immediate",
        triggerJson = "{}", targetKind = "child_of_current", agentName = null, thenKind = "none",
        state = "running", resultText = null, lastError = null, createdAt = 1, updatedAt = 1,
    )

    private fun event(type: String, at: Long, json: String) = AgentEventEntity(
        id = "$type-$at", taskId = "a", correlationId = "a", type = type, payloadJson = json, createdAt = at,
    )

    @Test
    fun `mid run grants add to the card's tools and folders`() {
        val c = TaskBoard.cards(
            listOf(task("a")),
            listOf(
                event(TaskBoard.EVENT_GRANT, 2, """{"claim":[],"write_paths":[],"tools":["novel-writing"]}"""),
                event(ToolGrantHub.EVENT_TOOL_REQUEST, 3, """{"tools":["browser"],"write_paths":[],"reason":"查资料"}"""),
                event(ToolGrantHub.EVENT_TOOL_GRANT, 4, """{"tools":["browser"],"write_paths":["$book/05_草稿"]}"""),
            ),
        ).single()
        assertEquals(listOf("novel-writing", "browser"), c.tools)
        assertEquals(listOf("$book/05_草稿"), c.writePaths)
    }

    @Test
    fun `exchange shows request and grant lines, hides the automatic notice`() {
        fun msg(role: String, text: String, at: Long) =
            CollabLog.Msg(role, """[{"type":"text","value":${org.json.JSONObject.quote(text)}}]""", at)
        val lines = CollabLog.exchange(
            listOf(
                msg("user", "写第 3 章", 1),
                msg("user", "${CollabLog.STEER_PREFIX}${CollabLog.GRANT_NOTICE_PREFIX} browser. It is available from now on.", 5),
                msg("user", "${CollabLog.STEER_PREFIX}节奏放慢", 6),
            ),
            listOf(
                event(ToolGrantHub.EVENT_TOOL_REQUEST, 3, """{"tools":["browser"],"write_paths":[],"reason":"查资料"}"""),
                event(ToolGrantHub.EVENT_TOOL_GRANT, 4, """{"tools":["browser"],"write_paths":[]}"""),
            ),
        )
        assertEquals(
            listOf(CollabLog.Kind.TEXT, CollabLog.Kind.TOOL_REQUEST, CollabLog.Kind.TOOL_GRANT, CollabLog.Kind.TEXT),
            lines.map { it.kind },
        )
        assertEquals("查资料", lines[1].text)
        assertEquals(listOf("browser"), lines[2].items)
        assertEquals("节奏放慢", lines[3].text)
    }
}
