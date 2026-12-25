package com.ai.assistance.quro.ui.chat

/**
 * [T-session-review-sidebar] 侧栏胶囊定位原审核卡的纯解析：
 * user_ask 卡就是 toolCallId 对应的 AssistantToolUse 行
 * （UserAskBlock 按 block.id == ask.toolCallId 匹配）。
 * 行被折叠进工具组时 flatItems 里没有它，返回所在 messageId，
 * 调用方据此展开折叠组后重试。
 */
internal object ReviewCardLocator {

    /** 已在 flatItems 中的目标行 key；被折叠或未加载时为 null。 */
    fun rowKey(items: List<FlatChatItem>, toolCallId: String): String? =
        items.firstOrNull {
            it is FlatChatItem.AssistantToolUse && it.block.id == toolCallId
        }?.key

    /** 目标工具块所在消息 id（展开折叠组用）；消息未加载时为 null。 */
    fun messageId(messages: List<ChatMessage>, toolCallId: String): String? =
        messages.firstOrNull { msg -> msg.toolBlocks.any { it.id == toolCallId } }?.id
}
