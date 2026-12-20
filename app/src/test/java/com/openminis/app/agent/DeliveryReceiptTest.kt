package com.openminis.app.agent

import com.ai.assistance.quro.agent.runtime.AgentEventEntity
import com.ai.assistance.quro.agent.runtime.AgentTaskEntity
import com.ai.assistance.quro.agent.runtime.DeliveryReceipt
import com.ai.assistance.quro.agent.runtime.TaskBoard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [OAO] 子会话单次交付回执单测：
 * - 终态过滤（不把计划中/进行中/未知冒充成功）
 * - 来源主会话与作品严格隔离（两部作品/相邻会话不串）
 * - 同一派活重试/续跑去重，连续两次人工派活各自保留
 * - 确定性事件主键（重启/重试不产生重复记录）
 * - 严禁凭正文/摘要关键词判定已合入；只认与作品和草稿对应的、经用户批准且实际成功的合并记录
 */
class DeliveryReceiptTest {

    private fun task(
        id: String,
        parentSessionId: String?,
        runSessionId: String? = "child-$id",
        title: String = "任务-$id",
        state: String = "done",
        correlationId: String = id,
        parentToolUseId: String? = null,
        result: String? = "审稿完成",
        lastError: String? = null,
        createdAt: Long = 100L,
        finishedAt: Long? = 200L,
    ) = AgentTaskEntity(
        id = id,
        correlationId = correlationId,
        parentSessionId = parentSessionId,
        runSessionId = runSessionId,
        parentToolUseId = parentToolUseId,
        title = title,
        origin = "tool",
        triggerKind = "immediate",
        triggerJson = "{}",
        targetKind = "child_of_current",
        agentName = "审稿编辑",
        thenKind = "none",
        state = state,
        resultText = result,
        lastError = lastError,
        createdAt = createdAt,
        updatedAt = finishedAt ?: createdAt,
        finishedAt = finishedAt,
    )

    private fun grant(taskId: String, writePaths: List<String>, at: Long = 110L): AgentEventEntity {
        val arr = org.json.JSONArray(writePaths).toString()
        return AgentEventEntity(
            id = "grant-$taskId-$at",
            taskId = taskId,
            type = TaskBoard.EVENT_GRANT,
            payloadJson = """{"claim":[],"write_paths":$arr}""",
            createdAt = at,
        )
    }

    @Test
    fun `single finished delegation produces one receipt only for its parent session`() {
        val t = task(id = "t1", parentSessionId = "work-a-main", runSessionId = "child-review-1", title = "审阅第一章")
        val forA = DeliveryReceipt.forParentSession("work-a-main", listOf(t), workId = "work-a")
        val forB = DeliveryReceipt.forParentSession("work-b-main", listOf(t), workId = "work-b")

        assertEquals(1, forA.size)
        val r = forA.single()
        assertEquals("t1", r.taskId)
        assertEquals("child-review-1", r.runSessionId)
        assertEquals("审阅第一章", r.title)
        assertEquals(DeliveryReceipt.DeliveryState.COMPLETED, r.state)
        assertEquals("已完成", r.stateLabel)
        assertEquals(DeliveryReceipt.DraftNotice.NONE, r.draftNotice)
        assertTrue("其他作品的主会话不应收到回执", forB.isEmpty())
    }

    @Test
    fun `non terminal tasks never produce delivery receipts`() {
        val tasks = listOf(
            task(id = "p", parentSessionId = "main", state = "pending", result = "计划中"),
            task(id = "r", parentSessionId = "main", state = "running", result = "进行中"),
            task(id = "u", parentSessionId = "main", state = "weird", result = "未知"),
        )
        assertTrue(DeliveryReceipt.forParentSession("main", tasks).isEmpty())
        assertNull(DeliveryReceipt.fromTaskRow(tasks[0]))
        assertNull(DeliveryReceipt.fromTaskRow(tasks[1]))
        assertNull(DeliveryReceipt.fromTaskRow(tasks[2]))
    }

    @Test
    fun `failed cancelled and timeout states report truthful status and fallback summary`() {
        val tasks = listOf(
            task(id = "f", parentSessionId = "main", state = "failed", result = null, lastError = "模型超时", finishedAt = 300),
            task(id = "c", parentSessionId = "main", state = "cancelled", result = null, finishedAt = 200),
            task(id = "o", parentSessionId = "main", state = "timeout", result = null, finishedAt = 100),
        )
        val receipts = DeliveryReceipt.forParentSession("main", tasks)
        assertEquals(listOf("f", "c", "o"), receipts.map { it.taskId })
        assertEquals("失败", receipts[0].stateLabel)
        assertEquals("模型超时", receipts[0].resultSummary)
        assertEquals("已取消", receipts[1].stateLabel)
        assertEquals("任务已取消", receipts[1].resultSummary)
        assertEquals("已超时", receipts[2].stateLabel)
        assertEquals("任务已超时", receipts[2].resultSummary)
    }

    @Test
    fun `retry and resume dedupe to one receipt while restart keeps deterministic eventId`() {
        val tasks = listOf(
            task(id = "d1-old", parentSessionId = "main", correlationId = "corr-1", parentToolUseId = "tool-1", state = "failed", createdAt = 10, finishedAt = 20),
            task(id = "d1-new", parentSessionId = "main", correlationId = "corr-1", parentToolUseId = "tool-1", state = "done", createdAt = 30, finishedAt = 40),
            task(id = "d2", parentSessionId = "main", correlationId = "corr-2", parentToolUseId = "tool-2", state = "done", createdAt = 50, finishedAt = 60),
        )
        val firstRun = DeliveryReceipt.forParentSession("main", tasks)
        val afterRestart = DeliveryReceipt.forParentSession("main", tasks)
        assertEquals(listOf("d2", "d1-new"), firstRun.map { it.taskId })
        assertEquals(firstRun.map { it.eventId }, afterRestart.map { it.eventId })
        assertEquals(DeliveryReceipt.eventId("d1-new"), DeliveryReceipt.eventId("d1-new"))
    }

    @Test
    fun `result body claiming merged without record is never shown as merged`() {
        val lyingTask = task(
            id = "lie",
            parentSessionId = "work-a-main",
            runSessionId = "branch-lie",
            result = "已完成润色，用户已确认合入正式稿 confirmed_merged",
        )
        val events = listOf(grant("lie", listOf("草稿分支区/branches/branch-lie/第001章.md")))

        val receipt = DeliveryReceipt.forParentSession(
            parentSessionId = "work-a-main",
            tasks = listOf(lyingTask),
            events = events,
            workId = "work-a",
        ).single()

        assertNotEquals(DeliveryReceipt.DraftNotice.CONFIRMED_MERGED, receipt.draftNotice)
        assertEquals(DeliveryReceipt.DraftNotice.PENDING_DRAFT, receipt.draftNotice)
        assertEquals("待审草稿，未改动正式稿", receipt.draftLabel)

        // Even with no writePaths, result keywords alone must never claim merged
        val lyingNoPath = task(
            id = "lie2",
            parentSessionId = "work-a-main",
            runSessionId = "branch-lie2",
            result = "已合入正式稿",
        )
        val noPathReceipt = DeliveryReceipt.forParentSession(
            parentSessionId = "work-a-main",
            tasks = listOf(lyingNoPath),
            workId = "work-a",
        ).single()
        assertEquals(DeliveryReceipt.DraftNotice.NONE, noPathReceipt.draftNotice)
    }

    @Test
    fun `approved but not merged record is not shown as merged`() {
        val t = task(id = "ap", parentSessionId = "work-a-main", runSessionId = "branch-ap", result = "已提交")
        val grantEvent = grant("ap", listOf("草稿分支区/branches/branch-ap/第001章.md"))
        val approvedOnly = DeliveryReceipt.MergeProof(
            workId = "work-a",
            branchId = "branch-ap",
            mergeId = "m-1",
            approvedByUser = true,
            mergeSucceeded = false,
        )
        val unapproved = approvedOnly.copy(mergeId = "m-2", approvedByUser = false, mergeSucceeded = true)
        val rolledBack = approvedOnly.copy(mergeId = "m-3", approvedByUser = true, mergeSucceeded = true, rolledBack = true)

        val receipt = DeliveryReceipt.forParentSession(
            parentSessionId = "work-a-main",
            tasks = listOf(t),
            events = listOf(grantEvent),
            workId = "work-a",
            mergeProofs = listOf(approvedOnly, unapproved, rolledBack),
        ).single()

        assertEquals(DeliveryReceipt.DraftNotice.PENDING_DRAFT, receipt.draftNotice)
    }

    @Test
    fun `only matching work and branch with approved successful merge shows merged`() {
        val taskA = task(id = "ta", parentSessionId = "work-a-main", runSessionId = "branch-a", result = "润色完成")
        val taskB = task(id = "tb", parentSessionId = "work-b-main", runSessionId = "branch-a", result = "另一部作品")
        val grantA = grant("ta", listOf("草稿分支区/branches/branch-a/第001章.md"))
        val grantB = grant("tb", listOf("草稿分支区/branches/branch-a/第001章.md"))
        val proofForA = DeliveryReceipt.MergeProof(
            workId = "work-a",
            branchId = "branch-a",
            mergeId = "20261220_001",
            approvedByUser = true,
            mergeSucceeded = true,
            rolledBack = false,
            mergedPaths = listOf("正文/第001章.md"),
        )
        val mergeEvent = DeliveryReceipt.mergeRecordEvent(
            id = "merge-ev-1",
            taskId = "ta",
            proof = proofForA,
            createdAt = 250L,
        )

        val receiptsA = DeliveryReceipt.forParentSession(
            parentSessionId = "work-a-main",
            tasks = listOf(taskA, taskB),
            events = listOf(grantA, grantB, mergeEvent),
            workId = "work-a",
        )
        val receiptsB = DeliveryReceipt.forParentSession(
            parentSessionId = "work-b-main",
            tasks = listOf(taskA, taskB),
            events = listOf(grantA, grantB, mergeEvent),
            workId = "work-b",
        )

        assertEquals(1, receiptsA.size)
        assertEquals(DeliveryReceipt.DraftNotice.CONFIRMED_MERGED, receiptsA.single().draftNotice)
        assertEquals("已确认合入正式稿", receiptsA.single().draftLabel)

        // Work B must stay isolated and never inherit Work A's merge record even with same branchId
        assertEquals(1, receiptsB.size)
        assertEquals(DeliveryReceipt.DraftNotice.PENDING_DRAFT, receiptsB.single().draftNotice)
    }

    @Test
    fun `unseen filter hides dismissed receipt ids`() {
        val t1 = task(id = "t1", parentSessionId = "main", finishedAt = 200)
        val t2 = task(id = "t2", parentSessionId = "main", finishedAt = 300)
        val all = DeliveryReceipt.forParentSession("main", listOf(t1, t2))
        val unseen = DeliveryReceipt.unseen(all, setOf("t2"))
        assertEquals(listOf("t1"), unseen.map { it.taskId })
    }
}
