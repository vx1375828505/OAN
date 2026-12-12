package com.ai.assistance.quro.core.novel

/**
 * [T-novel-find-replace] 编辑页「查找替换」用的纯文本工具：按字面找（区分大小写，不当正则），
 * 匹配不重叠，从前往后数。放在 core 里，好单测。
 */
object NovelTextFind {

    /** 每处匹配的起止（end 不含）。query 为空时没有匹配。 */
    fun matches(text: String, query: String): List<IntRange> {
        if (query.isEmpty() || text.length < query.length) return emptyList()
        val out = ArrayList<IntRange>()
        var from = 0
        while (true) {
            val at = text.indexOf(query, from)
            if (at < 0) break
            out += at until at + query.length
            from = at + query.length
        }
        return out
    }

    fun count(text: String, query: String): Int = matches(text, query).size

    /** 全部替换，返回新文本和替换了几处。没有匹配时原样返回。 */
    fun replaceAll(text: String, query: String, replacement: String): Pair<String, Int> {
        val hits = matches(text, query)
        if (hits.isEmpty()) return text to 0
        val sb = StringBuilder(text.length + hits.size * (replacement.length - query.length).coerceAtLeast(0))
        var last = 0
        for (r in hits) {
            sb.append(text, last, r.first)
            sb.append(replacement)
            last = r.last + 1
        }
        sb.append(text, last, text.length)
        return sb.toString() to hits.size
    }
}
