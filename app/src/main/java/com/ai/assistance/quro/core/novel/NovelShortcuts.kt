package com.ai.assistance.quro.core.novel

import java.io.File

/**
 * [T-novel-shortcuts] 自定义快捷指令（对应 Claude Code 的自定义斜杠指令）。
 *
 * 对话绑了书以后，输入框打 `/` 能看到「写下一章、去AI味、审本章、更新记忆」这几条内置指令，
 * 外加这本书自己的：规则目录下 `快捷指令/` 里的每个 `.md` 就是一条，文件名 = 指令名，
 * 内容 = 点下去以后填进输入框的整段话。点一下把整段话填进输入框，用户看得见、能改，再发送。
 *
 * 内容里写 `{{输入}}` 的地方，会换成用户打 `/` 之前已经在输入框里写的字（比如「第 12 章」）；
 * 没写 `{{输入}}` 时，用户的字接在末尾。书里的同名指令覆盖内置的。
 */
object NovelShortcuts {

    const val DIR = "快捷指令"
    const val INPUT = "{{输入}}"
    private const val MAX_COUNT = 30
    private const val MAX_CHARS = 4000

    data class Shortcut(
        val name: String,
        /** 菜单里第二行的说明。 */
        val subtitle: String,
        val body: String,
        val builtIn: Boolean,
    )

    val BUILT_IN: List<Shortcut> = listOf(
        Shortcut(
            name = "写下一章",
            subtitle = "读上一章和剧情记忆，先出场景卡等你点头再写",
            body = "按本书规矩写下一章。$INPUT\n" +
                "1. 先用 novel_write action=list 找到最新一章，读上一章结尾；用 novel_memory_query 读当前卷和人物状态。\n" +
                "2. 出本章场景卡（目标、冲突、转折、章尾钩子），等我确认。\n" +
                "3. 我点头后再写，写好先放进草稿给我看，我说可以了再写进正文。",
            builtIn = true,
        ),
        Shortcut(
            name = "去AI味",
            subtitle = "先体检列问题，确认后再改，旧版自动留底",
            body = "给这一章去 AI 味：$INPUT（没写章节就用最新一章）。\n" +
                "1. 先用 novel_review action=humanize 体检，按严重程度列出问题句和改法，等我确认。\n" +
                "2. 确认后用 novel_polish 只改这些地方，不动情节。",
            builtIn = true,
        ),
        Shortcut(
            name = "审本章",
            subtitle = "逻辑、人设、节奏、钩子，只出报告不改正文",
            body = "审读这一章：$INPUT（没写章节就用最新一章）。\n" +
                "从逻辑、人设、节奏、爽点、章尾钩子几方面审，按严重程度列问题，每条给出原句和建议。只出报告，不改正文。",
            builtIn = true,
        ),
        Shortcut(
            name = "更新记忆",
            subtitle = "按刚写完的章节更新当前卷和人物状态",
            body = "按刚写完的这一章更新剧情记忆。$INPUT\n" +
                "先用 novel_memory_query 读当前卷和人物状态，列出要新增或修改的条目（含新埋和已回收的伏笔）等我确认，确认后用 novel_memory_save 写回。",
            builtIn = true,
        ),
    )

    /** 这本书自己的快捷指令：规则目录下 `快捷指令/` 下的 `.md`，按文件名排序，最多 [MAX_COUNT] 条。 */
    fun fromBook(projectDir: File): List<Shortcut> {
        val hub = com.ai.assistance.quro.tools.NovelTools.resolveDir(
            projectDir, com.ai.assistance.quro.tools.NovelTools.RULE_DIR,
        )
        val dir = File(hub, DIR)
        val files = dir.listFiles()?.filter { it.isFile && it.name.endsWith(".md") }?.sortedBy { it.name }
            ?: return emptyList()
        return files.take(MAX_COUNT).mapNotNull { f ->
            val body = runCatching { f.readText(Charsets.UTF_8) }.getOrNull()?.trim()?.take(MAX_CHARS)
            if (body.isNullOrEmpty()) return@mapNotNull null
            val name = f.nameWithoutExtension.trim()
            if (name.isEmpty()) return@mapNotNull null
            val firstLine = body.lineSequence().map { it.trim().trimStart('#', '>', ' ') }.firstOrNull { it.isNotEmpty() }.orEmpty()
            // 说明行里的 {{输入}} 是给展开用的，菜单上不显示。
            Shortcut(name, firstLine.replace(INPUT, "").trim().trimEnd('：', ':').take(40), body, builtIn = false)
        }
    }

    /** 书里的在前；内置的里与书里同名的不再出现。 */
    fun merged(book: List<Shortcut>): List<Shortcut> {
        val names = book.map { it.name }.toSet()
        return book + BUILT_IN.filter { it.name !in names }
    }

    /** 点下指令后填进输入框的文字。 */
    fun expand(shortcut: Shortcut, userText: String?): String {
        val extra = userText?.trim().orEmpty()
        return if (shortcut.body.contains(INPUT)) {
            shortcut.body.replace(INPUT, extra)
        } else if (extra.isNotEmpty()) {
            shortcut.body + "\n\n" + extra
        } else {
            shortcut.body
        }
    }
}
