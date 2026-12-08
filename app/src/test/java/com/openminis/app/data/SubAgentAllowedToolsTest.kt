package com.ai.assistance.quro.data

import com.ai.assistance.quro.data.model.SubAgentDefinition
import com.ai.assistance.quro.data.model.SubAgentLimits
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [T-subagent-tool-gate] 工具白名单的钳制规则（纯模型，JVM 可跑）。
 *
 * 语义是"空 = 不限制"，所以默认值必须保住：老数据/老配置里没有这个字段，
 * 反序列化后是空表，行为必须跟以前完全一致——否则升级后所有子代理会突然失去全部工具。
 */
class SubAgentAllowedToolsTest {

    private fun def(tools: List<String>) = SubAgentDefinition(
        name = "polish",
        description = "只读润色",
        allowedTools = tools,
    )

    @Test
    fun `empty list means unrestricted`() {
        assertEquals(emptyList<String>(), def(emptyList()).clamped().allowedTools)
        // 空 = 不限制，这条注释在字段上写着，测试也钉住
        assertTrue(def(emptyList()).clamped().allowedTools.isEmpty())
    }

    @Test
    fun `duplicates and blanks are dropped, order kept`() {
        val clamped = def(listOf("file_read", " ", "file_read", "novel_write")).clamped().allowedTools
        assertEquals(listOf("file_read", "novel_write"), clamped)
    }

    @Test
    fun `list is bounded`() {
        val many = (1..40).map { "tool_$it" }
        val clamped = def(many).clamped().allowedTools
        assertEquals(SubAgentLimits.MAX_ALLOWED_TOOLS, clamped.size)
        assertEquals("tool_1", clamped.first())
    }

    @Test
    fun `over-limit reports itself before clamping`() {
        val many = (1..40).map { "tool_$it" }
        assertTrue(def(many).exceedsLimits)
        assertFalse(def(many).clamped().exceedsLimits)
    }
}
