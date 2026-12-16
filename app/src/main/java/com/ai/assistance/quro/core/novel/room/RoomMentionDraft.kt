package com.ai.assistance.quro.core.novel.room

/**
 * [T-novel-room-ui] 输入框里的 @ 补全（照 Codex Host 群聊输入框：打 @ 弹成员候选，点一下补全名字）。
 * 纯函数，单测直接跑。
 */
object RoomMentionDraft {

    /** 输入框末尾正在打的 @ 后面那一截（还没打空格）；末尾不是在打 @ 就返回 null。 */
    fun pendingQuery(draft: String): String? {
        val at = maxOf(draft.lastIndexOf('@'), draft.lastIndexOf('＠'))
        if (at < 0) return null
        if (at > 0 && draft[at - 1].let { it.isLetterOrDigit() && it.code < 128 }) return null // 邮箱
        val q = draft.substring(at + 1)
        if (q.any { it.isWhitespace() }) return null
        return q
    }

    /** 名字以 [query] 开头的在场成员（不含已移出），最多 [limit] 个；已经打全的不再提示。 */
    fun candidates(room: Room, query: String, limit: Int = 8): List<String> =
        room.members
            .filter { it.status != MemberStatus.REMOVED }
            .map { it.displayName }
            .filter { it.startsWith(query, ignoreCase = true) && !it.equals(query, ignoreCase = true) }
            .take(limit)

    /** 把末尾那截 @ 换成 `@名字 `。 */
    fun complete(draft: String, name: String): String {
        val at = maxOf(draft.lastIndexOf('@'), draft.lastIndexOf('＠'))
        require(at >= 0) { "no @ in draft" }
        return draft.substring(0, at) + "@" + name + " "
    }
}
