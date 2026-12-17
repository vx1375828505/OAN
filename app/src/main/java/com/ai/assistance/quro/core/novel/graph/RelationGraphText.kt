package com.ai.assistance.quro.core.novel.graph

/**
 * [T-novel-graph-ai] 关系图工具的文本面（纯函数）：给 AI 看的图摘要，和「按页读全书」的分页。
 */
object RelationGraphText {

    /** 一页正文的字数预算：够一次读完几章，又不至于一次塞爆上下文。 */
    const val PAGE_BUDGET = 9000

    /** 摘要的上限：几百条关系的书也只回这么多，剩下的说「还有 N 条」。 */
    const val SUMMARY_LIMIT = 9000

    /** 把整张图写成 AI 好读的几行。 */
    fun summary(title: String, relations: List<NovelRelationship>, people: List<GraphPerson>): String {
        val names = LinkedHashSet<String>()
        people.forEach { names.add(it.name) }
        relations.forEach { names.add(it.fromName); names.add(it.toName) }
        val sb = StringBuilder()
        sb.append("《").append(title).append("》关系图：").append(names.size).append(" 人，")
            .append(relations.size).append(" 条关系。\n")
        if (names.isEmpty()) {
            sb.append("（还是空的。用 action=source 按页读全书，认出人物和关系后用 action=upsert 写进来。）")
            return sb.toString()
        }
        if (people.isNotEmpty()) {
            sb.append("\n人物：\n")
            people.sortedByDescending { it.personRole?.rank ?: -1 }.forEach { p ->
                sb.append("- ").append(p.name)
                val bits = listOfNotNull(
                    p.personRole?.zh,
                    p.faction.ifBlank { null },
                    if (p.aliases.isNotEmpty()) "别名 " + p.aliases.joinToString("、") else null,
                )
                if (bits.isNotEmpty()) sb.append("（").append(bits.joinToString("，")).append("）")
                if (p.summary.isNotBlank()) sb.append("：").append(p.summary)
                sb.append('\n')
            }
        }
        if (relations.isNotEmpty()) {
            sb.append("\n关系：\n")
            var shown = 0
            for (r in relations) {
                val line = buildString {
                    val kind = r.relationKind
                    append("- ").append(r.fromName).append(if (kind.directed) " → " else " — ").append(r.toName)
                    append("｜").append(r.type)
                    if (r.type != kind.zh) append("（").append(kind.zh).append("）")
                    append("｜强度").append(r.strength)
                    if (r.description.isNotBlank()) append("｜").append(r.description)
                    if (r.evidence.isNotBlank()) append("｜依据：").append(r.evidence)
                    append('\n')
                }
                if (sb.length + line.length > SUMMARY_LIMIT) break
                sb.append(line)
                shown++
            }
            if (shown < relations.size) sb.append("…还有 ").append(relations.size - shown).append(" 条没列出。\n")
        }
        return sb.toString().trimEnd()
    }

    /** 一章：标题 + 正文。 */
    data class Chapter(val title: String, val text: String)

    /** 一页：第几章到第几章（从 1 数），和这一页的文字。 */
    data class Page(val text: String, val firstChapter: Int, val lastChapter: Int)

    /**
     * 分页：第 0 页是人物资料（人物卡、人物状态表），之后按章节顺序装页，
     * 一章太长就切开（切口标「续」），页与页不混章节的半截以外的东西。
     * 人物资料为空时第 0 页写明「没有人物卡」，页码仍从 0 起，AI 不用猜。
     */
    fun pages(cast: String, chapters: List<Chapter>, budget: Int = PAGE_BUDGET): List<Page> {
        val out = ArrayList<Page>()
        val castText = cast.trim().ifEmpty { "（这本书没有人物卡和人物状态表，直接从正文里认人物。）" }
        out.add(Page("【人物资料】\n" + castText.take(budget * 2), 0, 0))
        val buf = StringBuilder()
        var first = 0
        var last = 0
        fun flush() {
            if (buf.isNotEmpty()) {
                out.add(Page(buf.toString().trimEnd(), first, last))
                buf.setLength(0)
            }
        }
        chapters.forEachIndexed { i, ch ->
            val n = i + 1
            val body = ch.text.trim()
            if (body.isEmpty()) return@forEachIndexed
            var offset = 0
            var part = 0
            while (offset < body.length) {
                val room = budget - buf.length
                if (room < 600 && buf.isNotEmpty()) {
                    flush()
                    continue
                }
                if (buf.isEmpty()) first = n
                val take = minOf(room - ch.title.length - 8, body.length - offset).coerceAtLeast(1)
                buf.append("【").append(ch.title).append(if (part > 0) "（续）" else "").append("】\n")
                buf.append(body, offset, offset + take).append("\n\n")
                last = n
                offset += take
                part++
                if (offset < body.length) flush()
            }
        }
        flush()
        return out
    }

    /** 回给 AI 的一页：页眉写清楚第几页、哪几章、下一页怎么取。 */
    fun renderPage(pages: List<Page>, index: Int): String {
        val total = pages.size
        val p = pages[index]
        val head = if (index == 0) {
            "第 0/${total - 1} 页：人物资料"
        } else {
            "第 $index/${total - 1} 页：第 ${p.firstChapter}–${p.lastChapter} 章（全书 ${pages.maxOf { it.lastChapter }} 章）"
        }
        val tail = if (index < total - 1) {
            "\n\n——下一页用 page=${index + 1}。读完一两页就用 upsert 把认出的人物和关系写进去，别攒到最后。"
        } else {
            "\n\n——这是最后一页。把剩下认出的人物和关系 upsert 进去就完成了。"
        }
        return head + "\n\n" + p.text + tail
    }
}
