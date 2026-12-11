package com.openminis.app.agent

import com.ai.assistance.quro.agent.runtime.AgentEventEntity
import com.ai.assistance.quro.agent.runtime.AgentTaskEntity
import com.ai.assistance.quro.agent.runtime.CollabInbox
import com.ai.assistance.quro.agent.runtime.CollabToolEdit
import com.ai.assistance.quro.agent.runtime.TaskBoard
import com.ai.assistance.quro.agent.runtime.ToolGrantHub
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * [T-resume-keeps-tools] 续跑的子代理恢复当初的工具；同一段对话派出的几件活
 * （共用一个对话线索号 correlationId）在协作动态里各是各的。
 */
class ResumeKeepsToolsTest {

    /** 真实数据的样子：同一段对话的活 correlationId 一样，靠 parentToolUseId 区分是哪次派活。 */
    private fun task(id: String, toolUse: String, at: Long) = AgentTaskEntity(
        id = id, correlationId = "session-thread", parentSessionId = "s", parentToolUseId = toolUse,
        title = "任务$id", origin = "tool", triggerKind = "immediate", triggerJson = "{}",
        targetKind = "child_of_current", agentName = null, thenKind = "none",
        state = "running", resultText = null, lastError = null, createdAt = at, updatedAt = at,
    )

    private fun event(taskId: String, type: String, at: Long, json: String) = AgentEventEntity(
        id = "$taskId-$type-$at", taskId = taskId, correlationId = "session-thread", type = type, payloadJson = json, createdAt = at,
    )

    @Test
    fun `resume restores granted plus mid-run minus user removed`() {
        val events = listOf(
            event("a", TaskBoard.EVENT_GRANT, 1, """{"claim":[],"write_paths":[],"tools":["novel-writing","browser"]}"""),
            event("a", ToolGrantHub.EVENT_TOOL_GRANT, 2, """{"tools":["tomato-craft"],"write_paths":[]}"""),
            event("a", ToolGrantHub.EVENT_TOOL_GRANT, 3, CollabToolEdit.payload(emptyList(), listOf("browser"))),
        )
        assertEquals(listOf("novel-writing", "tomato-craft"), TaskBoard.grantedToolsForResume(events))
    }

    @Test
    fun `old task without a grant record keeps the old rule`() {
        assertNull(TaskBoard.grantedToolsForResume(emptyList()))
    }

    @Test
    fun `two tasks from one conversation stay two cards with their own tools and notes`() {
        val tasks = listOf(task("a", "tool-1", 1), task("b", "tool-2", 2), task("a2", "tool-1", 5))
        val events = listOf(
            event("a", TaskBoard.EVENT_GRANT, 1, """{"claim":[],"write_paths":[],"tools":["novel-writing"]}"""),
            event("b", TaskBoard.EVENT_GRANT, 2, """{"claim":[],"write_paths":[],"tools":["browser"]}"""),
            event("b", TaskBoard.EVENT_USER_NOTE, 3, """{"text":"只给 b 的"}"""),
        )
        val cards = TaskBoard.latestPerTask(TaskBoard.cards(tasks, events))
        assertEquals(listOf("a2", "b"), cards.map { it.taskId })
        assertEquals(listOf("novel-writing"), cards[0].tools)
        assertEquals(0, cards[0].userNoteCount)
        assertEquals(listOf("browser"), cards[1].tools)
        assertEquals(1, cards[1].userNoteCount)
        val unread = CollabInbox.unread(tasks, events)
        assertEquals(listOf("b"), unread.map { it.jobId })
    }
}
