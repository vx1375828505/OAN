package com.ai.assistance.quro.ui.chat

import com.ai.assistance.quro.agent.jobs.HelperRunner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [T-subagent-continue] 给**已经跑完**的子代理续派活儿。
 *
 * `resume` 现在分两种：救被杀掉的（[HelperRunner.resumeNotice]），和在完成的
 * 结果上继续派活（[HelperRunner.followUpNotice]）。这两条路的开场白不能混——
 * resumeNotice 明说"现场全丢了、重开页面重跑命令"，续派时上一份结果和工具结果
 * 都还在，照它说就会让模型白重做一遍。这里钉住文案与判定口径。
 */
class SubAgentContinueTest {

    @Test
    fun `follow-up notice carries the parent instruction verbatim`() {
        val text = HelperRunner.followUpNotice("再把结尾两段压到 300 字以内")
        assertTrue("the instruction must reach the model", text.contains("再把结尾两段压到 300 字以内"))
        assertTrue("it must say the previous result stands", text.contains("already finished"))
    }

    @Test
    fun `follow-up notice does not claim the live state was lost`() {
        val followUp = HelperRunner.followUpNotice("继续")
        val resume = HelperRunner.resumeNotice()
        assertFalse(
            "a continuation must not tell the model to reopen everything",
            followUp.contains("all live state is gone"),
        )
        assertTrue("the resume path keeps its own wording", resume.contains("all live state is gone"))
    }

    @Test
    fun `a finished run and a lost run are told apart by the block payload`() {
        fun parse(status: String) = parseHelperBlock(
            AssistantBlock(
                id = "t1",
                kind = "tool_use",
                content = """{"status":"$status","child_session_id":"child-1","title":"Research"}""",
                toolName = "subagent_task",
                toolTitle = "Research",
                toolStatus = ToolBlockStatus.SUCCESS,
            ),
        )
        val done = parse("completed")
        val lost = parse("running")
        assertEquals("a run the app lost reads as interrupted", "interrupted", lost.finished?.status)
        assertFalse(
            "a completed run is not interrupted, so it is only reachable with a message",
            done.finished?.status == "interrupted",
        )
        assertEquals("child-1", done.childSessionId)
    }
}
