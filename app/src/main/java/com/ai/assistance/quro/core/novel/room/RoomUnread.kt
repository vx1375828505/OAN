package com.ai.assistance.quro.core.novel.room

/**
 * [T-novel-room] 叫醒一个成员时，把它没读过的群消息打成一包（规则照 Codex Host 重写）。
 *
 * - 整包最多 16 KiB（UTF-8 字节），单条最多 4 KiB；长消息截断并提示用 `room_read` 读全文。
 * - 放不下时保留最新的，前面省略的条数写在开头。
 * - 纯函数，按字节算，不会把一个汉字劈成两半。
 */
object RoomUnread {
    const val TOTAL_BYTES = 16 * 1024
    const val MESSAGE_BYTES = 4 * 1024

    data class Pack(
        val text: String,
        /** 这一包里最后一条的序号；成员读完后已读推进到这里。 */
        val lastSeq: Long,
        val included: Int,
        val omittedEarlier: Int,
        val truncatedSeqs: List<Long>,
    )

    /**
     * [unread] 按序号升序；[nameOf] 给出每条消息的发言人（人、角色名、系统）。
     */
    fun pack(
        unread: List<RoomMessage>,
        nameOf: (RoomMessage) -> String,
        totalBytes: Int = TOTAL_BYTES,
        messageBytes: Int = MESSAGE_BYTES,
    ): Pack {
        if (unread.isEmpty()) return Pack("", 0, 0, 0, emptyList())
        val lines = ArrayList<String>()
        val truncated = ArrayList<Long>()
        var used = 0
        var omitted = 0
        for (m in unread.asReversed()) {
            val head = "[#${m.seq} ${nameOf(m)}] "
            val bodyLimit = (messageBytes - utf8Len(head)).coerceAtLeast(0)
            val body = if (utf8Len(m.text) > bodyLimit) {
                truncated += m.seq
                val hint = "…（太长截断，需要全文用 room_read 读第 ${m.seq} 条）"
                takeUtf8(m.text, (bodyLimit - utf8Len(hint)).coerceAtLeast(0)) + hint
            } else {
                m.text
            }
            val line = head + body
            val cost = utf8Len(line) + 1
            if (lines.isNotEmpty() && used + cost > totalBytes) {
                omitted = unread.size - lines.size
                break
            }
            lines += line
            used += cost
        }
        lines.reverse()
        val text = buildString {
            if (omitted > 0) append("（前面还有 ").append(omitted).append(" 条没放进来，需要时用 room_read 读）\n")
            lines.forEach { append(it).append('\n') }
        }.trimEnd('\n')
        return Pack(text, unread.last().seq, lines.size, omitted, truncated.reversed())
    }

    fun utf8Len(s: String): Int {
        var n = 0
        var i = 0
        while (i < s.length) {
            val c = s[i]
            n += when {
                c.code < 0x80 -> 1
                c.code < 0x800 -> 2
                Character.isHighSurrogate(c) && i + 1 < s.length && Character.isLowSurrogate(s[i + 1]) -> { i++; 4 }
                else -> 3
            }
            i++
        }
        return n
    }

    /** 取前 [maxBytes] 个 UTF-8 字节以内的完整字符。 */
    fun takeUtf8(s: String, maxBytes: Int): String {
        var n = 0
        var i = 0
        while (i < s.length) {
            val c = s[i]
            val pair = Character.isHighSurrogate(c) && i + 1 < s.length && Character.isLowSurrogate(s[i + 1])
            val w = when {
                c.code < 0x80 -> 1
                c.code < 0x800 -> 2
                pair -> 4
                else -> 3
            }
            if (n + w > maxBytes) break
            n += w
            i += if (pair) 2 else 1
        }
        return s.substring(0, i)
    }
}
