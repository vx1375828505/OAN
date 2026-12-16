package com.ai.assistance.quro.core.novel.room

/**
 * [T-novel-room] 群聊里的 @ 解析（规则照 Codex Host 群聊重写）。
 *
 * - `@名字` 和全角 `＠名字` 都算；`@all` / `@所有人` / `@everyone` 叫所有在场成员。
 * - 名字按成员显示名匹配，长的优先（「小明」「小明同学」都在时先认「小明同学」），英文不分大小写。
 * - 代码里的 @ 不算：``` 代码块和 `行内代码` 先抹掉再找。
 * - 邮箱那种 `a@b.com` 不算：@ 前面紧挨着字母或数字就跳过。
 * - 英文名后面紧跟字母数字不算（`@Bobby` 不会认成 `@Bob`）；中文名后面可以直接接字（`@小明你看`）。
 */
object RoomMentions {

    private val ALL_WORDS = listOf("所有人", "everyone", "all")

    data class Result(val memberIds: Set<String>, val all: Boolean) {
        val isEmpty: Boolean get() = memberIds.isEmpty() && !all
    }

    /** [candidates]：可以被 @ 的成员（一般是没被移出的）。 */
    fun parse(text: String, candidates: List<RoomMember>): Result {
        val masked = maskCode(text)
        val byName = candidates
            .filter { it.displayName.isNotBlank() }
            .sortedByDescending { it.displayName.length }
        val ids = linkedSetOf<String>()
        var all = false
        var i = 0
        while (i < masked.length) {
            val c = masked[i]
            if ((c == '@' || c == '＠') && (i == 0 || !masked[i - 1].isAsciiWordChar())) {
                val rest = i + 1
                val member = byName.firstOrNull { matchesAt(masked, rest, it.displayName) }
                if (member != null) {
                    ids += member.id
                    i = rest + member.displayName.length
                    continue
                }
                val word = ALL_WORDS.firstOrNull { matchesAt(masked, rest, it) }
                if (word != null) {
                    all = true
                    i = rest + word.length
                    continue
                }
            }
            i++
        }
        return Result(ids, all)
    }

    private fun matchesAt(s: String, at: Int, name: String): Boolean {
        if (at + name.length > s.length) return false
        if (!s.regionMatches(at, name, 0, name.length, ignoreCase = true)) return false
        val end = at + name.length
        if (end < s.length && name.last().isAsciiWordChar() && s[end].isAsciiWordChar()) return false
        return true
    }

    private fun Char.isAsciiWordChar(): Boolean = this in 'a'..'z' || this in 'A'..'Z' || this in '0'..'9' || this == '_'

    /** 把代码块和行内代码换成等长空格，位置不变。 */
    fun maskCode(text: String): String {
        val sb = StringBuilder(text)
        fun blank(from: Int, to: Int) {
            for (k in from until to.coerceAtMost(sb.length)) if (sb[k] != '\n') sb.setCharAt(k, ' ')
        }
        var i = 0
        while (i < text.length) {
            if (text.startsWith("```", i)) {
                val close = text.indexOf("```", i + 3)
                val end = if (close < 0) text.length else close + 3
                blank(i, end)
                i = end
                continue
            }
            if (text[i] == '`') {
                val close = text.indexOf('`', i + 1)
                val nl = text.indexOf('\n', i + 1)
                if (close > 0 && (nl < 0 || close < nl)) {
                    blank(i, close + 1)
                    i = close + 1
                    continue
                }
            }
            i++
        }
        return sb.toString()
    }
}
