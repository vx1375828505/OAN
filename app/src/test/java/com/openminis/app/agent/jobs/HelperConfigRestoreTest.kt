package com.ai.assistance.quro.agent.jobs

import com.ai.assistance.quro.data.db.ChatSessionEntity
import com.ai.assistance.quro.data.model.SubAgentDefinition
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HelperConfigRestoreTest {

    private fun child() = ChatSessionEntity(
        id = "child-1",
        title = "Outline chapter 3",
        modelId = "m",
        createdAt = 0,
        updatedAt = 0,
        parentSessionId = "main-1",
        parentToolUseId = "tool-9",
    )

    private fun outline() = SubAgentDefinition(
        id = "preset-outline",
        name = "Outline",
        description = "d",
        instructions = "draft only",
        allowedTools = listOf("novel_read"),
    )

    @Test
    fun `a main session is not given a helper config`() {
        val main = child().copy(id = "main-1", parentSessionId = null, parentToolUseId = null)
        assertNull(HelperConfigRestore.build(main, "Outline", outline(), "job", "t", "sub", listOf("novel_read")))
    }

    @Test
    fun `a restored child keeps its parent, agent limits and granted tools, and drops write paths`() {
        val restored = HelperConfigRestore.build(
            session = child(),
            agentName = "Outline",
            definition = outline(),
            jobId = "job-1",
            title = "Outline chapter 3",
            tierUsed = "sub",
            grantedTools = listOf("novel_read"),
        )!!
        assertEquals("main-1", restored.parentSessionId)
        assertEquals("tool-9", restored.parentToolUseId)
        assertEquals("job-1", restored.jobId)
        assertEquals(listOf("novel_read"), restored.allowedTools)
        assertEquals(listOf("novel_read"), restored.grantedTools)
        assertEquals("draft only", restored.agentInstructions)
        assertEquals(HelperModelTier.SUB, restored.tierUsed)
        assertTrue(restored.allowedWritePaths.isEmpty())
    }

    @Test
    fun `a child whose agent is gone does not come back with every tool`() {
        val restored = HelperConfigRestore.build(
            session = child(),
            agentName = "Renamed Away",
            definition = null,
            jobId = null,
            title = null,
            tierUsed = null,
            grantedTools = null,
        )!!
        assertEquals(listOf(HelperConfigRestore.UNRESOLVED_TOOL), restored.allowedTools)
        assertTrue(restored.allowedWritePaths.isEmpty())
        assertEquals("main-1", restored.parentSessionId)
    }
}
