package com.openminis.app.agent

import com.ai.assistance.quro.agent.runtime.AgentEventEntity
import com.ai.assistance.quro.agent.runtime.AgentTaskEntity
import com.ai.assistance.quro.agent.runtime.CollabInbox
import com.ai.assistance.quro.agent.runtime.CollabLog
import com.ai.assistance.quro.agent.runtime.CollabToolEdit
import com.ai.assistance.quro.agent.runtime.TaskBoard
import com.ai.assistance.quro.agent.runtime.ToolGrantHub
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [T-collab-tool-edit] 协作动态卡片上用户手动加减工具：比出增减、关工具的钩子、
 * 卡片上的工具清单、时间线、总管收到的那句话。
 */
class CollabToolEditTest {

    private fun task(id: String) = AgentTaskEntity(
        id = id, correlationId = id, title = "任务$id", origin = "tool", triggerKind = "immediate",
        triggerJson = "{}", targetKind = "child_of_current", agentName = null, thenKind = "none",
        state = "running", resultText = null, lastError = null, createdAt = 1, updatedAt = 1,
    )

    private fun event(type: String, at: Long, json: String) = AgentEventEntity(
        id = "$type-$at", taskId = "a", correlationId = "a", type = type, payloadJson = json, createdAt = at,
    )

    @Test
    fun `diff splits what to turn on and what to turn off`() {
        val (added, removed) = ToolGrantHub.diff(listOf("novel-writing", "browser"), listOf("novel-writing", "tomato-craft"))
        assertEquals(listOf("tomato-craft"), added)
        assertEquals(listOf("browser"), removed)
        assertEquals(emptyList<String>() to emptyList<String>(), ToolGrantHub.diff(listOf("a"), listOf("a")))
    }

    @Test
    fun `revoke only reaches a job with a live hook, and edit needs both hooks`() {
        assertFalse(ToolGrantHub.revoke("no-such-job", listOf("x")))
        assertFalse(ToolGrantHub.canEdit("job-edit"))
        var got: List<String>? = null
        ToolGrantHub.registerGrantHook("job-edit") { _, _ -> }
        assertFalse(ToolGrantHub.canEdit("job-edit"))
        ToolGrantHub.registerRevokeHook("job-edit") { got = it }
        assertTrue(ToolGrantHub.canEdit("job-edit"))
        assertTrue(ToolGrantHub.revoke("job-edit", listOf("browser")))
        assertEquals(listOf("browser"), got)
    }

    @Test
    fun `card tools follow grants and user removals in time order`() {
        val c = TaskBoard.cards(
            listOf(task("a")),
            listOf(
                event(TaskBoard.EVENT_GRANT, 2, """{"claim":[],"write_paths":[],"tools":["novel-writing","browser"]}"""),
                event(ToolGrantHub.EVENT_TOOL_GRANT, 3, CollabToolEdit.payload(listOf("tomato-craft"), listOf("browser"))),
                // 之后总管又批了一次浏览器：以最新为准
                event(ToolGrantHub.EVENT_TOOL_GRANT, 4, """{"tools":["browser"],"write_paths":[]}"""),
                event(ToolGrantHub.EVENT_TOOL_GRANT, 5, CollabToolEdit.payload(emptyList(), listOf("novel-writing"))),
            ),
        ).single()
        assertEquals(listOf("tomato-craft", "browser"), c.tools)
    }

    @Test
    fun `timeline puts user edits under the user, removals on their own line, notice hidden`() {
        fun msg(role: String, text: String, at: Long) =
            CollabLog.Msg(role, """[{"type":"text","value":${org.json.JSONObject.quote(text)}}]""", at)
        val lines = CollabLog.exchange(
            listOf(
                msg("user", "写第 3 章", 1),
                msg("user", CollabLog.STEER_PREFIX + ToolGrantHub.userEditNotice(listOf("tomato-craft"), listOf("browser")), 4),
            ),
            listOf(event(ToolGrantHub.EVENT_TOOL_GRANT, 3, CollabToolEdit.payload(listOf("tomato-craft"), listOf("browser")))),
        )
        assertEquals(listOf(CollabLog.Kind.TEXT, CollabLog.Kind.TOOL_GRANT, CollabLog.Kind.TOOL_REVOKE), lines.map { it.kind })
        assertEquals(CollabLog.Speaker.USER, lines[1].speaker)
        assertEquals(CollabLog.Speaker.USER, lines[2].speaker)
        assertEquals(listOf("browser"), lines[2].items)
    }

    @Test
    fun `lead hears about user edits until it writes a collab note`() {
        val edit = event(ToolGrantHub.EVENT_TOOL_GRANT, 3, CollabToolEdit.payload(emptyList(), listOf("browser")))
        val leadGrant = event(ToolGrantHub.EVENT_TOOL_GRANT, 2, """{"tools":["browser"],"write_paths":[]}""")
        val unread = CollabInbox.unread(listOf(task("a")), listOf(leadGrant, edit))
        assertEquals(1, unread.size)
        assertTrue(unread[0].text.contains("removed: browser"))
        val handled = CollabInbox.unread(
            listOf(task("a")),
            listOf(leadGrant, edit, event(TaskBoard.EVENT_COLLAB_NOTE, 4, """{"summary":"知道了"}""")),
        )
        assertTrue(handled.isEmpty())
    }
}
