package com.openminis.app.agent

import com.ai.assistance.quro.agent.jobs.HelperRunner
import com.ai.assistance.quro.agent.runtime.AgentEventEntity
import com.ai.assistance.quro.agent.runtime.AgentTaskEntity
import com.ai.assistance.quro.agent.runtime.CollabInbox
import com.ai.assistance.quro.agent.runtime.CollabLog
import com.ai.assistance.quro.agent.runtime.TaskBoard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [T-collab-feed] 协作动态：卡片状态、一句话摘要、原话往来、留言送达总管；
 * [T-subagent-tools-grant] 派活时点名给的工具。
 */
class CollabFeedTest {

    private fun task(
        id: String,
        createdAt: Long,
        state: String = "done",
        correlationId: String = id,
    ) = AgentTaskEntity(
        id = id,
        correlationId = correlationId,
        title = "任务$id",
        origin = "tool",
        triggerKind = "immediate",
        triggerJson = "{}",
        targetKind = "child_of_current",
        agentName = null,
        thenKind = "none",
        state = state,
        resultText = null,
        lastError = null,
        createdAt = createdAt,
        updatedAt = createdAt,
    )

    private fun event(taskId: String, type: String, at: Long, json: String, corr: String? = taskId) = AgentEventEntity(
        id = "$taskId-$type-$at",
        taskId = taskId,
        correlationId = corr,
        type = type,
        payloadJson = json,
        createdAt = at,
    )

    private fun note(taskId: String, at: Long, summary: String, waiting: Boolean = false, corr: String? = taskId) =
        event(taskId, TaskBoard.EVENT_COLLAB_NOTE, at, """{"summary":"$summary","waiting_on_user":$waiting}""", corr)

    private fun userNote(taskId: String, at: Long, text: String, corr: String? = taskId) =
        event(taskId, TaskBoard.EVENT_USER_NOTE, at, """{"text":"$text"}""", corr)

    // ---------------- 卡片 ----------------

    @Test
    fun `board state has only four values`() {
        fun state(s: String, waiting: Boolean = false): TaskBoard.BoardState {
            val events = if (waiting) listOf(note("a", 2, "等你看", waiting = true)) else emptyList()
            return TaskBoard.cards(listOf(task("a", 1, state = s)), events).single().boardState
        }
        assertEquals(TaskBoard.BoardState.RUNNING, state("pending"))
        assertEquals(TaskBoard.BoardState.RUNNING, state("running"))
        assertEquals(TaskBoard.BoardState.STUCK, state("failed"))
        assertEquals(TaskBoard.BoardState.STUCK, state("timeout"))
        assertEquals(TaskBoard.BoardState.DONE, state("done"))
        assertEquals(TaskBoard.BoardState.WAITING, state("done", waiting = true))
        // 还在跑的活，就算标过等你，也先显示进行中
        assertEquals(TaskBoard.BoardState.RUNNING, state("running", waiting = true))
    }

    @Test
    fun `latest summary wins and later plain note clears waiting`() {
        val c = TaskBoard.cards(
            listOf(task("a", 1)),
            listOf(note("a", 5, "已验收"), note("a", 3, "等你拍板", waiting = true)),
        ).single()
        assertEquals("已验收", c.summary)
        assertFalse(c.waitingOnUser)
        assertEquals(TaskBoard.BoardState.DONE, c.boardState)
    }

    @Test
    fun `grant tools are read, old grants have none`() {
        val withTools = TaskBoard.cards(
            listOf(task("a", 1)),
            listOf(event("a", TaskBoard.EVENT_GRANT, 2, """{"claim":[],"write_paths":[],"tools":["novel-writing","browser"]}""")),
        ).single()
        assertEquals(listOf("novel-writing", "browser"), withTools.tools)
        assertEquals(emptyList<String>(), TaskBoard.parseGrantTools("""{"claim":[]}"""))
        assertEquals(emptyList<String>(), TaskBoard.parseGrantTools("broken"))
    }

    @Test
    fun `resumed run shares the delegation's grant, notes and one card`() {
        val tasks = listOf(
            task("first", 1, state = "failed", correlationId = "c1"),
            task("resumed", 5, state = "done", correlationId = "c1"),
            task("other", 3),
        )
        val events = listOf(
            event("first", TaskBoard.EVENT_GRANT, 2, """{"claim":[],"write_paths":[],"tools":["novel-writing"]}""", corr = "c1"),
            userNote("first", 4, "开头重写", corr = "c1"),
            note("resumed", 6, "已返工", corr = "c1"),
        )
        val cards = TaskBoard.latestPerTask(TaskBoard.cards(tasks, events))
        assertEquals(listOf("resumed", "other"), cards.map { it.taskId })
        val r = cards.first()
        assertEquals(listOf("novel-writing"), r.tools)
        assertEquals("已返工", r.summary)
        assertEquals(1, r.userNoteCount)
    }

    // ---------------- 原话往来 ----------------

    private fun msg(role: String, text: String, at: Long) =
        CollabLog.Msg(role, """[{"type":"text","value":${org.json.JSONObject.quote(text)}}]""", at)

    @Test
    fun `exchange keeps brief, replies and user notes in time order`() {
        val lines = CollabLog.exchange(
            listOf(
                msg("user", "写第 12 章初稿", 1),
                msg("assistant", "", 2),
                msg("user", "<system-reminder>context</system-reminder>", 3),
                msg("tool", "工具结果", 4),
                msg("assistant", "初稿写好了，在草稿里", 6),
            ),
            listOf(userNote("a", 5, "节奏放慢点")),
        )
        assertEquals(
            listOf(CollabLog.Speaker.SUPERVISOR, CollabLog.Speaker.USER, CollabLog.Speaker.AGENT),
            lines.map { it.speaker },
        )
        assertEquals("写第 12 章初稿", lines[0].text)
        assertEquals("节奏放慢点", lines[1].text)
    }

    @Test
    fun `text parts are joined, other parts and bad json skipped`() {
        assertEquals(
            "甲\n乙",
            CollabLog.textOf("""[{"type":"text","value":"甲"},{"type":"tool_use","value":"x"},{"type":"text","value":"乙"}]"""),
        )
        assertEquals("", CollabLog.textOf("not json"))
    }

    @Test
    fun `very long lines are clipped`() {
        val line = CollabLog.exchange(listOf(msg("assistant", "字".repeat(CollabLog.MAX_CHARS + 50), 1))).single()
        assertEquals(CollabLog.MAX_CHARS + 1, line.text.length)
        assertTrue(line.text.endsWith("…"))
    }

    // ---------------- 留言送达总管 ----------------

    @Test
    fun `notes after the latest summary are unread, earlier ones handled`() {
        val tasks = listOf(task("a", 1), task("b", 1))
        val events = listOf(
            userNote("a", 2, "旧留言"),
            note("a", 3, "已处理"),
            userNote("a", 4, "新留言"),
            userNote("b", 2, "b 的留言"),
        )
        val unread = CollabInbox.unread(tasks, events)
        assertEquals(listOf("新留言", "b 的留言"), unread.map { it.text })
        val block = CollabInbox.promptBlock(unread)!!
        assertTrue(block.startsWith("<user_notes_on_tasks>"))
        assertTrue(block.contains("collab_note"))
        assertTrue(block.contains("新留言"))
        assertNull(CollabInbox.promptBlock(emptyList()))
    }

    @Test
    fun `unread note points at the latest run of the delegation`() {
        val tasks = listOf(task("first", 1, correlationId = "c1"), task("resumed", 5, correlationId = "c1"))
        val unread = CollabInbox.unread(tasks, listOf(userNote("first", 2, "留言", corr = "c1"))).single()
        assertEquals("resumed", unread.jobId)
    }

    // ---------------- 派活点名给工具 ----------------

    @Test
    fun `tools default to none`() {
        assertTrue(HelperRunner.parseArgs("""{"task":"x"}""").tools.isEmpty())
    }

    @Test
    fun `tools accept commas, chinese commas and arrays, deduped and capped`() {
        assertEquals(
            listOf("novel-writing", "genre-xiuxian_zc", "browser"),
            HelperRunner.parseArgs("""{"task":"x","tools":" novel-writing，genre-xiuxian_zc, browser ,novel-writing"}""").tools,
        )
        assertEquals(
            listOf("novel-writing", "tomato-craft"),
            HelperRunner.parseArgs("""{"task":"x","tools":["novel-writing","tomato-craft"]}""").tools,
        )
        val many = (1..20).joinToString(",") { "t$it" }
        assertEquals(HelperRunner.MAX_GRANTED_TOOLS, HelperRunner.parseArgs("""{"task":"x","tools":"$many"}""").tools.size)
    }
}
