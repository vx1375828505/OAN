package com.ai.assistance.quro.tools

import android.content.Context
import com.ai.assistance.quro.data.model.AgentToolDefinition
import com.ai.assistance.quro.data.model.AgentToolParam
import com.ai.assistance.quro.sandbox.PRootKernel
import org.json.JSONObject
import java.io.File

/**
 * OAN 小说写作工具集 —— 基于 OpenMinis 原生工具契约。
 *
 * 直接读写 `/var/minis/mounts/<name>/` 挂载目录下的小说项目（纯文本 .txt 章节），
 * 不依赖旧 ZorvAI 的 `QuroTool` 契约和 Android 私有存储。
 *
 * 单一复合工具 `novel_write`（action 枚举分发），参照 browser_use 的模式。
 */
object NovelTools {
    const val NAME = "novel_write"
    const val DEFAULT_PROJECT = "/var/minis/mounts/小说/小说项目"
    /** 目录名：优先无序号（novel-project 模板），回退带序号（存量项目，如 03_正文/）。 */
    const val TEXT_DIR = "正文"
    const val RULE_DIR = "项目中枢"
    const val BACKUP_DIR = "草稿"

    private const val TEXT_DIR_LEGACY = "03_正文"
    private const val RULE_DIR_LEGACY = "01_项目中枢"
    /** [T-audit] 绑定工作区自动铺的模板叫 `000_项目中枢`：以前工具只认上面两种，新书查规则全落空。 */
    private const val RULE_DIR_TEMPLATE = "000_项目中枢"
    private const val BACKUP_DIR_LEGACY = "05_草稿"

    /**
     * 解析项目下的标准目录：先找无序号（新模板），再回落带序号（旧库 / 存量项目）。
     * 两套目录并存时以无序号为准；都不存在则返回无序号路径，供错误信息展示。
     *
     * 为什么需要它：novel-project 模板建出的库是无序号的（正文/项目中枢/草稿），
     * 而 2026-11 之前建的存量项目是带序号的（03_正文/01_项目中枢/05_草稿）。
     * 只认一种会让另一类项目直接失效。
     */
    fun resolveDir(project: File, dirName: String): File {
        val primary = File(project, dirName)
        if (primary.isDirectory) return primary
        val legacyNames = when (dirName) {
            TEXT_DIR -> listOf(TEXT_DIR_LEGACY)
            RULE_DIR -> listOf(RULE_DIR_TEMPLATE, RULE_DIR_LEGACY)
            BACKUP_DIR -> listOf(BACKUP_DIR_LEGACY)
            else -> return primary
        }
        return legacyNames.map { File(project, it) }.firstOrNull { it.isDirectory } ?: primary
    }

    private val ACTIONS = listOf("list", "read", "write", "search", "stats", "rule", "backup", "versions", "undo")

    fun definition(): AgentToolDefinition = AgentToolDefinition(
        name = NAME,
        description = "小说写作工具：操作挂载目录下的纯文本章节（第NNN章：标题.txt）。" +
            "action=list 列出全部章节；read 读取章节；write 把 content_file 写入章节（覆盖前先确认）；" +
            "search 全文搜索关键词（一致性检查辅助）；stats 统计章数/字数；rule 读取写作规则文件；" +
            "backup 把章节备份到 草稿/（兼容 05_草稿/）（规则.1 铁律：改前必做）。" +
            "write 覆盖前会自动把旧版存进 草稿/改稿前/；versions 列出某章的历史版本；" +
            "undo 把某章退回到一个旧版（version 不填 = 最近一版；退回前当前内容也会先存一份）。",
        parameters = mapOf(
            "tool_title" to AgentToolParam("string", "A concise 5-10 word summary of what this tool call does, shown to the user. Use the same language as the user."),
            "action" to AgentToolParam("string", "Operation to perform", enumValues = ACTIONS),
            "project_path" to AgentToolParam("string", "小说项目根目录（默认 $DEFAULT_PROJECT）。必须是 /var/minis/ 下的路径。"),
            "chapter" to AgentToolParam("string", "章节号或文件名（如 第005章 或 第005章：躺平第一日.txt）。read/write/backup 必填。"),
            "keyword" to AgentToolParam("string", "全文搜索关键词。search 必填。"),
            "content_file" to AgentToolParam("string", "修改后章节内容的完整文件路径（先用 file_write 写好，再传路径过来）。write 必填。"),
            "rule_name" to AgentToolParam("string", "规则文件名（如 规则.1（精修流程）.md 或 禁则·句式.md）。rule 必填。"),
            "version" to AgentToolParam("string", "undo 用：要退回的旧版文件名（versions 列出来的那个）。不填 = 最近一版。"),
        ),
        required = listOf("tool_title", "action"),
        propertyOrdering = listOf("tool_title", "action", "project_path", "chapter", "keyword", "content_file", "rule_name", "version"),
    )

    fun execute(argsJson: String, sessionId: String, context: Context): ToolExecutionResult {
        val args = try { JSONObject(argsJson) } catch (_: Exception) { JSONObject() }
        val action = args.optString("action", "").trim().lowercase()
        // [T-novel-workspace-truth] 缺省值不再写死：按用户实际绑定的工作区找第一本小说项目。
        // 写死 `/var/minis/mounts/小说/小说项目` 只对开发机成立，别的用户一进来就是
        // "Project directory not found"，而他人明明在设置里绑了工作区。
        // [T-novel-work-inherit] 带上会话：这段对话绑了哪本书就默认用哪本（子代理拿的是父会话 id）。
        val fallback = NovelProjectLocator.defaultProject(context, sessionId)
        val projectPath = args.optString("project_path", fallback)
            .ifBlank { fallback }
        val toolTitle = args.optString("tool_title", NAME)

        // 解析 /var/minis/... 路径到宿主文件系统
        val projectDir = PRootKernel.resolveSessionHostPath(sessionId, projectPath, context)
            ?: return ToolExecutionResult("Error: Cannot resolve project path: $projectPath", false, toolTitle = toolTitle)
        if (!projectDir.isDirectory) {
            return ToolExecutionResult("Error: Project directory not found: $projectPath", false, toolTitle = toolTitle)
        }

        return when (action) {
            "list" -> listChapters(projectDir, toolTitle)
            "read" -> readChapter(args, projectDir, toolTitle)
            "write" -> writeChapter(args, projectDir, sessionId, context, toolTitle)
            "search" -> searchKeyword(args, projectDir, toolTitle)
            "stats" -> stats(projectDir, toolTitle)
            "rule" -> readRule(args, projectDir, toolTitle)
            "backup" -> backupChapter(args, projectDir, toolTitle)
            "versions" -> listVersions(args, projectDir, toolTitle)
            "undo" -> undoChapter(args, projectDir, toolTitle)
            else -> ToolExecutionResult("Error: Unknown action '$action'. Valid: ${ACTIONS.joinToString("/")}", false, toolTitle = toolTitle)
        }
    }

    private fun textDir(project: File): File = resolveDir(project, TEXT_DIR)

    private fun naturalKey(name: String): Pair<Int, String> {
        val m = Regex("(\\d+)").find(name)
        return (m?.groupValues?.get(1)?.toIntOrNull() ?: 99999) to name
    }

    private fun txtFiles(dir: File): List<File> =
        // sortedBy 要求选择器返回 Comparable<R>；naturalKey 返回 Pair（非 Comparable），
        // 因此用 compareBy 显式按（编号, 文件名）两键排序。
        dir.listFiles()?.filter { it.isFile && it.name.endsWith(".txt") }
            ?.sortedWith(compareBy({ naturalKey(it.name).first }, { naturalKey(it.name).second }))
            ?: emptyList()

    private fun listChapters(project: File, toolTitle: String): ToolExecutionResult {
        val dir = textDir(project)
        if (!dir.isDirectory) return ToolExecutionResult("Error: $TEXT_DIR 目录不存在于 ${project.name}", false, toolTitle = toolTitle)
        val files = txtFiles(dir)
        if (files.isEmpty()) return ToolExecutionResult("（无章节文件）", true, toolTitle = toolTitle)
        val sb = StringBuilder()
        var total = 0L
        for (f in files) {
            total += f.length()
            val first = f.bufferedReader().use { it.readLine() } ?: ""
            sb.append("${f.name}  (${f.length()} 字节)  ${first.take(60)}\n")
        }
        sb.append("\n共 ${files.size} 章，约 $total 字节")
        return ToolExecutionResult(sb.toString(), true, toolTitle = toolTitle)
    }

    private fun resolveChapter(args: JSONObject, project: File, toolTitle: String): File? {
        val chapter = args.optString("chapter", "").trim()
        if (chapter.isBlank()) return null
        val chapterNum = Regex("(\\d+)").find(chapter)?.groupValues?.get(1)?.toIntOrNull() ?: return null
        val dir = textDir(project)
        if (!dir.isDirectory) return null
        return txtFiles(dir).firstOrNull { f ->
            Regex("(\\d+)").find(f.name)?.groupValues?.get(1)?.toIntOrNull() == chapterNum
        }
    }

    private fun readChapter(args: JSONObject, project: File, toolTitle: String): ToolExecutionResult {
        val chapter = resolveChapter(args, project, toolTitle)
            ?: return ToolExecutionResult("Error: 找不到章节 '${args.optString("chapter", "")}'", false, toolTitle = toolTitle)
        val content = chapter.readText()
        return ToolExecutionResult(
            "# ${chapter.name}\n\n$content\n\n---\n（共 ${content.length} 字符）",
            true,
            toolTitle = toolTitle,
        )
    }

    private fun writeChapter(
        args: JSONObject, project: File,
        sessionId: String, context: Context,
        toolTitle: String,
    ): ToolExecutionResult {
        val chapter = resolveChapter(args, project, toolTitle)
            ?: return ToolExecutionResult("Error: 找不到章节 '${args.optString("chapter", "")}'", false, toolTitle = toolTitle)
        val contentFileArg = args.optString("content_file", "")
        if (contentFileArg.isBlank()) return ToolExecutionResult("Error: write 需要 content_file 参数（先用 file_write 写好修改后的章节内容，再传路径）", false, toolTitle = toolTitle)
        val contentFile = PRootKernel.resolveSessionHostPath(sessionId, contentFileArg, context)
            ?: return ToolExecutionResult("Error: Cannot resolve content_file: $contentFileArg", false, toolTitle = toolTitle)
        if (!contentFile.isFile) return ToolExecutionResult("Error: content_file 不存在: $contentFileArg", false, toolTitle = toolTitle)
        // [T-novel-supervisor] 总管模式：正文只能从这本书的 草稿/ 搬进来（写手子代理写、用户点头后搬），
        // 助理自己现写的内容进不了正文。
        if (com.ai.assistance.quro.core.novel.NovelSupervisorMode.isOn(context, sessionId) &&
            !com.ai.assistance.quro.core.novel.NovelSupervisorMode.isDraftFile(project, contentFile)
        ) {
            return ToolExecutionResult(
                "Error: 总管模式下不亲自写正文。请把这章派给写手子代理（write_paths 只给本书的 " +
                    "${com.ai.assistance.quro.core.novel.ChapterVersions.draftDir(project).name}/），验收合格并经用户点头后，" +
                    "再用 content_file 指向那份草稿写入。",
                false, toolTitle = toolTitle,
            )
        }
        val content = contentFile.readText()
        // 空内容保护：content_file 指向空文件/纯空白文件时会把正文清空（数据损坏）。
        if (content.trim().isEmpty()) {
            return ToolExecutionResult(
                "Error: content_file 内容为空（${contentFileArg}），未写入 ${chapter.name}——" +
                    "正文不允许被写成空文件。",
                false, toolTitle = toolTitle,
            )
        }
        val before = runCatching { chapter.readText() }.getOrNull()
        // [T-novel-undo] 覆盖前先存旧版；旧版存不下来就不动正文。
        val saved = try {
            com.ai.assistance.quro.core.novel.ChapterVersions.snapshot(
                project, chapter, com.ai.assistance.quro.core.novel.ChapterVersions.REASON_AI,
            )
        } catch (e: Exception) {
            return ToolExecutionResult(
                "Error: 旧版存档失败（${e.message}），为防丢稿没有写入 ${chapter.name}。",
                false, toolTitle = toolTitle,
            )
        }
        // [T-audit] 原子顶替：写一半出错不会留下半截正文。
        try {
            com.ai.assistance.quro.core.novel.NovelFileSafety.replaceText(chapter, content)
        } catch (e: Exception) {
            return ToolExecutionResult("Error: 写入 ${chapter.name} 失败（${e.message}），原文未动。", false, toolTitle = toolTitle)
        }
        val undoHint = saved?.let {
            "；旧版已存到 ${com.ai.assistance.quro.core.novel.ChapterVersions.relPath(project, it)}，" +
                "要退回就用 action=undo"
        }.orEmpty()
        // [T-novel-post-write-check] 写完自动检查：结果后面附一份自检，AI 顺手汇报。
        val check = runCatching { NovelPostWriteCheck.report(project, chapter.nameWithoutExtension, before, content) }.getOrDefault("")
        // [T-novel-graph-ai] 关系图由 AI 维护：写完一章顺手提醒一句，有变化才更新，没变化不用调。
        val graphHint = "\n\n关系图：这一章如果有新人物出场、或人物关系有变化（结仇、和好、拜师、表白、反目……），" +
            "用 novel_relation_graph action=upsert 写进去，evidence 写「${chapter.nameWithoutExtension.take(20)} 什么事」；没有变化就不用调。"
        return ToolExecutionResult("已写入 ${chapter.name}（${content.length} 字符）$undoHint$check$graphHint", true, toolTitle = toolTitle)
    }

    /** [T-novel-undo] 列出某章的历史版本（只读）。 */
    private fun listVersions(args: JSONObject, project: File, toolTitle: String): ToolExecutionResult {
        val chapter = resolveChapter(args, project, toolTitle)
            ?: return ToolExecutionResult("Error: 找不到章节 '${args.optString("chapter", "")}'", false, toolTitle = toolTitle)
        val all = com.ai.assistance.quro.core.novel.ChapterVersions.list(project, chapter)
        if (all.isEmpty()) return ToolExecutionResult("${chapter.name} 还没有历史版本。", true, toolTitle = toolTitle)
        val fmt = java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.US)
        val sb = StringBuilder("${chapter.name} 的历史版本（最新在前，共 ${all.size} 份）：\n")
        all.take(MAX_VERSIONS_LISTED).forEach { v ->
            sb.append("- ${v.file.name}｜${v.reason}｜${fmt.format(java.util.Date(v.savedAt))}｜${v.chars} 字\n")
        }
        if (all.size > MAX_VERSIONS_LISTED) sb.append("（更早的 ${all.size - MAX_VERSIONS_LISTED} 份没列出）\n")
        sb.append("退回某一版：action=undo，version=<上面的文件名>；不填 version 就退回最近一版。")
        return ToolExecutionResult(sb.toString(), true, toolTitle = toolTitle)
    }

    /** [T-novel-undo] 把某章退回到一个旧版；退回前当前内容也先存一份，所以退回本身也能撤回。 */
    private fun undoChapter(args: JSONObject, project: File, toolTitle: String): ToolExecutionResult {
        val chapter = resolveChapter(args, project, toolTitle)
            ?: return ToolExecutionResult("Error: 找不到章节 '${args.optString("chapter", "")}'", false, toolTitle = toolTitle)
        val wanted = args.optString("version", "").trim()
        val version = com.ai.assistance.quro.core.novel.ChapterVersions.find(project, chapter, wanted)
            ?: return ToolExecutionResult(
                if (wanted.isEmpty()) "Error: ${chapter.name} 还没有历史版本，无可退回。"
                else "Error: 找不到旧版 '$wanted'，先用 action=versions 看看有哪些。",
                false, toolTitle = toolTitle,
            )
        val saved = try {
            com.ai.assistance.quro.core.novel.ChapterVersions.restore(project, chapter, version.file)
        } catch (e: Exception) {
            return ToolExecutionResult("Error: 退回失败（${e.message}），${chapter.name} 未动。", false, toolTitle = toolTitle)
        }
        val keep = saved?.let { "；退回前的内容存到了 ${com.ai.assistance.quro.core.novel.ChapterVersions.relPath(project, it)}" }.orEmpty()
        return ToolExecutionResult("已把 ${chapter.name} 退回到「${version.file.name}」$keep", true, toolTitle = toolTitle)
    }

    private const val MAX_VERSIONS_LISTED = 20

    /** 规则子目录往下找几层（`文章精修规则/_专项规则字典/x.md` 是 2 层）。 */
    private const val RULE_SEARCH_DEPTH = 3

    private fun searchKeyword(args: JSONObject, project: File, toolTitle: String): ToolExecutionResult {
        val keyword = args.optString("keyword", "").trim()
        if (keyword.isBlank()) return ToolExecutionResult("Error: search 需要 keyword 参数", false, toolTitle = toolTitle)
        val dir = textDir(project)
        if (!dir.isDirectory) return ToolExecutionResult("Error: $TEXT_DIR 目录不存在", false, toolTitle = toolTitle)
        val sb = StringBuilder()
        var found = 0
        for (f in txtFiles(dir)) {
            val lines = f.readLines()
            for ((i, line) in lines.withIndex()) {
                if (keyword in line) {
                    sb.append("${f.name}:${i + 1}: ${line.trim().take(200)}\n")
                    found++
                    if (found >= 500) break
                }
            }
            if (found >= 500) break
        }
        return if (found == 0) {
            ToolExecutionResult("（全书未找到 '$keyword'）", true, toolTitle = toolTitle)
        } else {
            ToolExecutionResult("共 $found 处命中：\n\n${sb.toString()}", true, toolTitle = toolTitle)
        }
    }

    private fun stats(project: File, toolTitle: String): ToolExecutionResult {
        val dir = textDir(project)
        if (!dir.isDirectory) return ToolExecutionResult("Error: $TEXT_DIR 目录不存在", false, toolTitle = toolTitle)
        val files = txtFiles(dir)
        var totalChars = 0
        for (f in files) totalChars += f.readText().length
        val avg = if (files.isNotEmpty()) totalChars / files.size else 0
        return ToolExecutionResult(
            "章节数：${files.size}\n总字符数：$totalChars\n平均每章：$avg 字符",
            true,
            toolTitle = toolTitle,
        )
    }

    /**
     * 规则子目录白名单：只有这些目录里的 .md 算「规则」。
     * `剧情记忆`（019_当前卷 / 020_人物状态总表）是**状态**，`词造数据库`（热梗 / 桥段 / 参考手法）
     * 是**素材**——把它们当规则返回，等于让 AI 拿状态或词条去改稿，是实质性的错。
     * `禁则` / `逻辑判断` 是用户真实库里可能存在的历史目录，保留兼容。
     */
    private val RULE_DIR_WHITELIST = listOf("写文规则", "文章精修规则", "禁则", "逻辑判断")

    /** 明确排除的子目录（状态 / 素材）：无论白名单怎么配都不许命中。 */
    private val RULE_DIR_EXCLUDED = setOf("剧情记忆", "词造数据库")

    private fun readRule(args: JSONObject, project: File, toolTitle: String): ToolExecutionResult {
        val ruleName = args.optString("rule_name", "").trim()
        if (ruleName.isBlank()) return ToolExecutionResult("Error: rule 需要 rule_name 参数", false, toolTitle = toolTitle)
        val ruleDir = resolveDir(project, RULE_DIR)
        val searchDirs = ruleSearchDirs(ruleDir)

        // 1) 精确匹配：ruleDir 顶层 + 规则目录下的同名文件
        val exact = mutableListOf<File>()
        val top = File(ruleDir, ruleName)
        if (top.isFile) exact.add(top)
        for (d in searchDirs) {
            val f = File(d, ruleName)
            if (f.isFile) exact.add(f)
        }
        // [T-audit] 专项规则可能收在更深一层（如 `文章精修规则/_专项规则字典/072_文风.md`）：
        // 顶层没命中就在规则子目录里按完整文件名往下找。
        if (exact.isEmpty() && !ruleName.contains('/') && !ruleName.contains('\\')) {
            for (d in searchDirs) {
                runCatching {
                    d.walkTopDown().maxDepth(RULE_SEARCH_DEPTH)
                        .firstOrNull { it.isFile && (it.name == ruleName || it.nameWithoutExtension == ruleName) }
                        ?.let { exact.add(it) }
                }
                if (exact.isNotEmpty()) break
            }
        }
        // [T-audit] rule_name 是模型给的：`../../别的书/设定.md` 这类能跳出本书读别处文件，按真实路径挡掉。
        exact.retainAll { com.ai.assistance.quro.core.novel.NovelFileSafety.isInside(ruleDir, it) }
        if (exact.isNotEmpty()) {
            return ToolExecutionResult(exact.first().readText(), true, toolTitle = toolTitle)
        }

        // 2) 归一化前缀匹配：文件名带全角括号说明（015_规则.3a（写法总纲）.md）时，
        //    用户多半只打 `015` 或 `015_规则.3a`——去括号后按前缀比，
        //    `015` 要同时命中 3a 与 3i 两条，两条都列出来让用户选，不替他挑一条。
        val needle = normalizeRuleName(ruleName)
        val fuzzy = mutableListOf<File>()
        for (d in searchDirs) {
            runCatching {
                d.walkTopDown()
                    .filter { it.isFile && NovelEnhanceSupport.isRuleTextFile(it) }
                    .filter { normalizeRuleName(it.name).startsWith(needle) }
                    .forEach { hit -> if (fuzzy.none { it.absolutePath == hit.absolutePath }) fuzzy.add(hit) }
            }
        }
        if (fuzzy.size == 1) {
            return ToolExecutionResult(fuzzy[0].readText(), true, toolTitle = toolTitle)
        }
        if (fuzzy.size > 1) {
            val list = fuzzy.joinToString("\n") { "- ${ruleRelPath(ruleDir, it)}" }
            return ToolExecutionResult(
                "Error: 规则名 '$ruleName' 有歧义，命中 ${fuzzy.size} 条，请指定完整文件名再取：\n$list\n" +
                    "（用 rule_name=<完整文件名> 重新调用即可拿到其中一份原文。）",
                false, toolTitle = toolTitle,
            )
        }
        return ToolExecutionResult("Error: 找不到规则 '$ruleName'。可在 $RULE_DIR/ 或其子目录中查找。", false, toolTitle = toolTitle)
    }

    /**
     * 规则检索目录：优先白名单目录（写文规则 / 文章精修规则 / 禁则 / 逻辑判断）；
     * 项目里一个白名单目录都没有时（老库结构不同），退化为「非排除目录」的子目录，
     * 但 `剧情记忆` / `词造数据库` 仍然排除。
     */
    private fun ruleSearchDirs(ruleDir: File): List<File> {
        val dirs = runCatching {
            ruleDir.listFiles()?.filter { it.isDirectory }?.toList()
        }.getOrNull().orEmpty()
        val whitelist = dirs.filter { it.name in RULE_DIR_WHITELIST }
        if (whitelist.isNotEmpty()) return whitelist
        return dirs.filter { it.name !in RULE_DIR_EXCLUDED }
    }

    /** 规则名归一化：去掉全角括号说明与 .md 后缀（015_规则.3a（写法总纲）.md → 015_规则.3a）。 */
    private fun normalizeRuleName(name: String): String {
        var s = name.trim()
        val open = s.indexOf("（")
        if (open >= 0) {
            val close = s.indexOf("）", open)
            s = if (close > open) s.substring(0, open) + s.substring(close + 1) else s.substring(0, open)
        }
        if (s.endsWith(".md", ignoreCase = true)) s = s.substring(0, s.length - 3)
        return s.trim()
    }

    /** 候选规则相对 ruleDir 的路径（给用户看清楚是哪几条）。 */
    private fun ruleRelPath(ruleDir: File, f: File): String {
        val rootAbs = ruleDir.absolutePath
        val abs = f.absolutePath
        val rel = if (abs.startsWith("$rootAbs${File.separator}")) abs.substring(rootAbs.length + 1) else f.name
        return rel.replace(File.separatorChar, '/')
    }

    private fun backupChapter(args: JSONObject, project: File, toolTitle: String): ToolExecutionResult {
        val chapter = resolveChapter(args, project, toolTitle)
            ?: return ToolExecutionResult("Error: 找不到章节 '${args.optString("chapter", "")}'", false, toolTitle = toolTitle)
        val backupDir = resolveDir(project, BACKUP_DIR)
        backupDir.mkdirs()
        val stamp = java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss")
            .format(java.time.LocalDateTime.now())
        val baseName = chapter.nameWithoutExtension
        // [T-audit] 同一秒内备份两次会撞名把上一份盖掉：撞名就加 _2、_3。
        val dst = com.ai.assistance.quro.core.novel.NovelFileSafety.uniqueFile(backupDir, "${baseName}_备份_${stamp}", "txt")
        val backupName = dst.name
        com.ai.assistance.quro.core.novel.NovelFileSafety.replaceText(dst, chapter.readText())
        return ToolExecutionResult("已备份 ${chapter.name} -> $BACKUP_DIR/$backupName", true, toolTitle = toolTitle)
    }
}
