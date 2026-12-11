package com.openminis.app.agent

import com.ai.assistance.quro.agent.runtime.AgentEventEntity
import com.ai.assistance.quro.agent.runtime.AgentTaskEntity
import com.ai.assistance.quro.agent.runtime.TaskBoard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [T-task-board] 任务栏拼卡：谁做 / 领料 / 写到哪 / 状态 / 结果。
 */
class TaskBoardTest {

    private fun task(
        id: String,
        createdAt: Long,
        state: String = "done",
        correlationId: String = id,
        agentName: String? = null,
        result: String? = null,
        lastError: String? = null,
    ) = AgentTaskEntity(
        id = id,
        correlationId = correlationId,
        title = "任务$id",
        origin = "tool",
        triggerKind = "immediate",
        triggerJson = "{}",
        targetKind = "child_of_current",
        agentName = agentName,
        thenKind = "none",
        state = state,
        resultText = result,
        lastError = lastError,
        createdAt = createdAt,
        updatedAt = createdAt,
    )

    private fun grant(taskId: String, at: Long, json: String) = AgentEventEntity(
        id = "$taskId-$at",
        taskId = taskId,
        type = TaskBoard.EVENT_GRANT,
        payloadJson = json,
        createdAt = at,
    )

    @Test
    fun `newest task comes first`() {
        val cards = TaskBoard.cards(listOf(task("a", 1), task("b", 5), task("c", 3)), emptyList())
        assertEquals(listOf("b", "c", "a"), cards.map { it.taskId })
    }

    @Test
    fun `grant fills claim and write paths`() {
        val cards = TaskBoard.cards(
            listOf(task("a", 1, agentName = "大纲师")),
            listOf(grant("a", 2, """{"claim":["/var/minis/mounts/小说/书/大纲.md"],"write_paths":["/var/minis/mounts/小说/书/草稿"]}""")),
        )
        val c = cards.single()
        assertEquals("大纲师", c.agentName)
        assertTrue(c.grantKnown)
        assertEquals(listOf("/var/minis/mounts/小说/书/大纲.md"), c.claimPaths)
        assertEquals(listOf("/var/minis/mounts/小说/书/草稿"), c.writePaths)
    }

    @Test
    fun `grant carries acceptance criteria, old grants have none`() {
        val cards = TaskBoard.cards(
            listOf(task("a", 1), task("b", 2)),
            listOf(
                grant("a", 3, """{"claim":[],"write_paths":[],"acceptance":["字数 2500-3500","第12章玉佩伏笔回收"]}"""),
                grant("b", 4, """{"claim":[],"write_paths":[]}"""),
            ),
        ).associateBy { it.taskId }
        assertEquals(listOf("字数 2500-3500", "第12章玉佩伏笔回收"), cards.getValue("a").acceptance)
        assertTrue("上线前的派活记录没有验收点，不报错", cards.getValue("b").acceptance.isEmpty())
    }

    @Test
    fun `task without grant says unknown, not read only`() {
        val c = TaskBoard.cards(listOf(task("a", 1)), emptyList()).single()
        assertFalse("任务栏上线前派的活没有授权记录，不能当成只读", c.grantKnown)
        assertTrue(c.writePaths.isEmpty())
    }

    @Test
    fun `empty grant means read only with no material`() {
        val c = TaskBoard.cards(listOf(task("a", 1)), listOf(grant("a", 2, """{"claim":[],"write_paths":[]}"""))).single()
        assertTrue(c.grantKnown)
        assertTrue(c.claimPaths.isEmpty())
        assertTrue(c.writePaths.isEmpty())
    }

    @Test
    fun `latest grant wins and broken json is ignored`() {
        val cards = TaskBoard.cards(
            listOf(task("a", 1), task("b", 2)),
            listOf(
                grant("a", 5, """{"claim":["new"],"write_paths":[]}"""),
                grant("a", 3, """{"claim":["old"],"write_paths":[]}"""),
                grant("b", 4, "not json"),
            ),
        ).associateBy { it.taskId }
        assertEquals(listOf("new"), cards.getValue("a").claimPaths)
        assertFalse(cards.getValue("b").grantKnown)
    }

    @Test
    fun `failed task shows the error, status is mapped`() {
        val c = TaskBoard.cards(
            listOf(task("a", 1, state = "failed", result = "部分结果", lastError = "context_near_capacity")),
            emptyList(),
        ).single()
        assertEquals(TaskBoard.Status.FAILED, c.status)
        assertEquals("context_near_capacity", c.result)
        assertEquals(TaskBoard.Status.UNKNOWN, TaskBoard.statusOf("weird"))
    }

    @Test
    fun `result preview is one line and truncated`() {
        val long = "第一行\n\n" + "字".repeat(TaskBoard.RESULT_PREVIEW_CHARS * 2)
        val c = TaskBoard.cards(listOf(task("a", 1, result = long)), emptyList()).single()
        val preview = c.resultPreview!!
        assertFalse(preview.contains("\n"))
        assertTrue(preview.endsWith("…"))
        assertEquals(TaskBoard.RESULT_PREVIEW_CHARS + 1, preview.length)
        assertNull(TaskBoard.cards(listOf(task("b", 1, result = "  ")), emptyList()).single().resultPreview)
    }

    // ---------------- [T-assistant-carry-over] 跨天接续 ----------------

    private val today = 10L * 24 * 60 * 60 * 1000
    private val hour = 60L * 60 * 1000

    @Test
    fun `carry over keeps unfinished work from before today only`() {
        val cards = TaskBoard.cards(
            listOf(
                task("failed-yesterday", today - hour, state = "failed"),
                task("timeout-yesterday", today - 2 * hour, state = "timeout"),
                task("done-yesterday", today - 3 * hour, state = "done"),
                task("cancelled-yesterday", today - 4 * hour, state = "cancelled"),
                task("failed-today", today + hour, state = "failed"),
                task("failed-long-ago", today - 30L * 24 * hour, state = "failed"),
            ),
            emptyList(),
        )
        val ids = TaskBoard.carryOver(cards, today).map { it.taskId }
        assertEquals(listOf("failed-yesterday", "timeout-yesterday"), ids)
    }

    @Test
    fun `carry over looks at the latest run of a delegation only`() {
        val cards = TaskBoard.cards(
            listOf(
                task("first", today - 5 * hour, state = "failed", correlationId = "tool-1"),
                task("resumed", today - 2 * hour, state = "done", correlationId = "tool-1"),
                task("other", today - 3 * hour, state = "failed", correlationId = "tool-2"),
            ),
            emptyList(),
        )
        assertEquals(listOf("other"), TaskBoard.carryOver(cards, today).map { it.taskId })
    }
}
