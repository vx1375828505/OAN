package com.ai.assistance.quro.core.novel

/**
 * [T-author-profile] 作者画像的**硬门**：没有证据的条目，代码层面就不许写进去。
 *
 * ## 为什么要有这道门
 * 让 AI"预测作者是什么口味"很容易滑成算命：模型说一句"他偏好快节奏"，没有任何依据，
 * 攒了二十条之后这份画像就变成一堆看起来很专业、实际无法追溯的断言，
 * 反过来污染 AI 的判断——它开始拿自己的猜测当用户的要求。
 *
 * 所以第一条也是最硬的一条规矩放在代码里：**每一条画像必须带证据**，
 * 证据要能被第三个人复核（哪一章、原文哪句、改成了哪句）。
 * 这条不写在提示词里，因为提示词是劝告；写在这里，是因为它必须拦得住。
 *
 * ## 刻意不做的事
 * - **不给作者的人格定性**。不写"他是暴躁的人""他比较内向"，只写可核查的行为事实
 *   （"删掉了 12 处解释性旁白"）。人格词由 [PERSONALITY_WORDS] 直接拒掉。
 * - **不存分数**。没有"偏好可信度 0.83"这种数值——它不可追溯，也没法被推翻。
 * - **不做自动汇总**。画像条目一条条写、一条条改；不搞"系统帮你归纳成一段结论"。
 *
 * ## 存哪
 * 和工作区里其他资料一样是普通文件（建议 `00_项目导引/作者画像.md`），
 * 用户能打开看、能自己改、能整份删掉。渲染格式见 [renderMarkdown]。
 */
object AuthorProfileGate {

    /** 允许的条目类型：全部是**可核查的行为**，没有"性格"这一类。 */
    enum class Kind(val label: String) {
        /** 删改习惯：他总把什么改掉、改成什么 */
        DELETION("删改习惯"),

        /** 节奏偏好：长句/短句、爆点密集/留白 */
        PACING("节奏偏好"),

        /** 口味边界：能接受到多狠、哪些题材明确不要 */
        TABOO("口味边界"),

        /** 用词口径：哪些词、哪些腔调他明确不喜欢 */
        WORDING("用词口径"),

        /** 结构偏好：章长、开篇方式、章尾处理 */
        STRUCTURE("结构偏好"),
    }

    /** 一条证据：必须能定位，且带原文。只有"感觉"不算证据。 */
    data class Evidence(
        /** 定位：章号、文件名或"第003章 删改"。 */
        val where: String,
        /** 原文/被删掉的句子（可截断），用来复核。 */
        val quote: String,
    )

    /** 一条画像。 */
    data class Entry(
        val kind: Kind,
        val statement: String,
        val evidence: List<Evidence>,
    )

    /** 校验结果。是被拒的话 [reason] 一定是给人看的一句话。 */
    sealed interface Verdict {
        data object Ok : Verdict
        data class Rejected(val reason: String) : Verdict
    }

    /**
     * 人格定性词。**命中即拒**——这不是"建议改成事实描述"，而是直接不让写。
     * 词表刻意短：只收那些一旦写进画像就一定会被当成结论的词。
     */
    private val PERSONALITY_WORDS = listOf(
        "暴躁", "内向", "外向", "懒惰", "勤奋", "温柔", "刻薄", "敏感", "粗心", "细心",
        "固执", "随和", "自卑", "自大", "情绪化", "理性", "感性", "完美主义", "拖延",
        "性格", "脾气", "人品", "人格",
    )

    /** 证据引文最短长度：一两个字没法复核，等于没有证据。 */
    private const val MIN_QUOTE_LENGTH = 4

    /** 一条画像最多带几条证据——不是越多越好，能复核就行。 */
    const val MAX_EVIDENCE = 5

    /**
     * 硬门本体。**顺序有讲究**：先拦人格定性，再查证据——
     * 因为"他脾气暴躁"这种句子即使配了证据也不该存在。
     */
    fun validate(entry: Entry): Verdict {
        val statement = entry.statement.trim()
        if (statement.isEmpty()) return Verdict.Rejected("画像是空的，不能写")
        if (statement.length > 160) return Verdict.Rejected("一条画像不要超过 160 字，写短才看得清、改得动")

        val hit = PERSONALITY_WORDS.firstOrNull { statement.contains(it) }
        if (hit != null) {
            return Verdict.Rejected(
                "拒绝写人格定性（命中「$hit」）。画像只收可核查的行为事实，" +
                    "比如「删掉了 12 处解释性旁白」，而不是「他是粗心的人」。",
            )
        }

        if (entry.evidence.isEmpty()) {
            return Verdict.Rejected(
                "没有证据，不许写。至少给一条：哪一章/哪个文件 + 原文是哪句。" +
                    "凭感觉的画像会变成 AI 拿自己的猜测当用户的要求。",
            )
        }
        if (entry.evidence.size > MAX_EVIDENCE) {
            return Verdict.Rejected("证据最多 $MAX_EVIDENCE 条，多的请挑最能说明问题的")
        }
        entry.evidence.forEachIndexed { i, e ->
            if (e.where.trim().isEmpty()) {
                return Verdict.Rejected("第 ${i + 1} 条证据没写位置（章号或文件名），没法复核")
            }
            if (e.quote.trim().length < MIN_QUOTE_LENGTH) {
                return Verdict.Rejected("第 ${i + 1} 条证据的原文太短，至少要 $MIN_QUOTE_LENGTH 个字才复核得了")
            }
        }
        return Verdict.Ok
    }

    /** 批量校验：任一条不过就整批不写，避免写出半份画像。 */
    fun validateAll(entries: List<Entry>): Verdict {
        entries.forEachIndexed { i, e ->
            when (val v = validate(e)) {
                is Verdict.Rejected -> return Verdict.Rejected("第 ${i + 1} 条：${v.reason}")
                Verdict.Ok -> Unit
            }
        }
        return Verdict.Ok
    }

    /**
     * 渲染成 markdown：条目 + 证据都摊开写，**用户点开就能看见依据**，
     * 不需要去问 AI"你凭什么这么说"。
     */
    fun renderMarkdown(entries: List<Entry>): String = buildString {
        appendLine("# 作者画像")
        appendLine()
        appendLine("> 由 AI 在改稿过程中累积，每条都必须带证据。没有证据的条目不进来。")
        appendLine("> 你可以直接改这份文件，或整份删掉——AI 只是把它当参考，不当结论。")
        appendLine()
        entries.forEach { e ->
            appendLine("## ${e.kind.label}")
            appendLine()
            appendLine("- ${e.statement.trim()}")
            e.evidence.forEach { ev ->
                appendLine("  - 依据：${ev.where.trim()} — 「${ev.quote.trim()}」")
            }
            appendLine()
        }
    }
}