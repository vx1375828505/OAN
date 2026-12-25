package com.ai.assistance.quro.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** [T-session-review-sidebar] 胶囊按 toolCallId 定位原 user_ask 卡行。 */
class ReviewCardLocatorTest {

    private fun toolRow(messageId: String, toolCallId: String) =
        FlatChatItem.AssistantToolUse(
            messageId,
            AssistantBlock(toolCallId, "tool_use", toolName = "user_ask"),
            emptyList(),
        )

    @Test
    fun `finds exact card among many pending in same session`() {
        val items = listOf(
            toolRow("m1", "tool-a"),
            FlatChatItem.AssistantText("m1", AssistantBlock("t1", "text", content = "hi"), false, "hi"),
            toolRow("m2", "tool-b"),
            toolRow("m3", "tool-c"),
        )
        assertEquals("tool:m2:tool-b", ReviewCardLocator.rowKey(items, "tool-b"))
        assertEquals("tool:m1:tool-a", ReviewCardLocator.rowKey(items, "tool-a"))
        assertNull(ReviewCardLocator.rowKey(items, "tool-missing"))
    }

    @Test
    fun `folded card resolves message for expanding its run`() {
        val items = listOf(
            FlatChatItem.AssistantToolGroup("m2", "tool-a", 3, 0, 0, null, expanded = false),
        )
        // 折叠时行不在 flatItems 里，靠 messageId 展开折叠组后重试。
        assertNull(ReviewCardLocator.rowKey(items, "tool-b"))
        val messages = listOf(
            ChatMessage(
                id = "m2",
                role = "assistant",
                content = "",
                toolBlocks = listOf(
                    AssistantBlock("tool-a", "tool_use"),
                    AssistantBlock("tool-b", "tool_use", toolName = "user_ask"),
                ),
            ),
        )
        assertEquals("m2", ReviewCardLocator.messageId(messages, "tool-b"))
        assertNull(ReviewCardLocator.messageId(messages, "tool-missing"))
    }
}
