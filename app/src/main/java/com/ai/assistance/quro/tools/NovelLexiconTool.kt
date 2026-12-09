package com.ai.assistance.quro.tools

import android.content.Context
import com.ai.assistance.quro.data.model.AgentToolDefinition
import com.ai.assistance.quro.data.model.AgentToolParam
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Anise Write 词库取用工具（`novel_lexicon`）—— 把 081 的四条纪律变成**查得到**的约束。
 *
 * ## 为什么要这个工具（实测理由，不是审美判断）
 * 词造数据库 26 份 / 32467 字，是子代理 `instructions` 上限（4000 字）的 8 倍，
 * 而且按 081 附一「只追加不删改」只会越来越大——**塞不进提示词**。
 * 更要命的是 081 那四条纪律：同梗不跨章重复、网词每章≤2、一次只开一库取 1–3 条、
 * 过气词标而不删——**没有一条能靠读 markdown 执行**，因为模型不知道某梗第几章用过。
 * 本工具补的就是这笔账：查得到、记下来、重复了会告警。
 *
 * ## 只读库 + 一个账本，别的一律不写
 * 词库本体是**工作区里的 markdown**，本工具**不改它一个字**（主人拍板：改资料回工作区，
 * 而且 081 规定刷新只追加、由刷库轮负责）。唯一写入的是账本
 * `<项目中枢>/词库使用记录.md`（词库目录的上一层，不混进词库本身），且**只追加行**，
 * 符合「只追加不删改」。2026-12-10 数据库维护工具从软件里移除后，旧书的
 * `08_数据库维护/词库使用记录.md` 若还在原处就继续沿用（断点续跑，不另起一本账）。
 *
 * ## 为什么不解析成结构化条目
 * 26 份文件的写法各不相同（有的列表、有的表格、有的带四档分节）。硬造一个解析器
 * 会把「猜出来的结构」当成事实返回，比不解析更坏。所以这里**按行取原文**：
 * 命中哪行就返回哪行，行号带着，模型自己判断。结构化留给以后真有统一格式时再说。
 */
object NovelLexiconTool {

    const val NAME = "novel_lexicon"

    private val ACTIONS = listOf("list", "query", "mark", "stats")

    /** 081 §五「一次只开一个库，取一至三条即停」的硬上限。 */
    private const val MAX_TAKE = 3

    private const val LEX_DIR_NAME = "词造数据库"

    /** 词库目录的两种父路径（新库 `01_项目中枢/`，存量旧库 `项目中枢/`）。 */
    private val LEX_PARENTS = listOf("01_项目中枢", "项目中枢", "000_项目中枢")

    /** 使用账本的文件名。 */
    private const val LEDGER_NAME = "词库使用记录.md"

    /** 旧书的账本位置（数据库维护目录时代）。还在就接着用。 */
    private val LEGACY_LEDGER_RELS = listOf(
        "08_数据库维护/$LEDGER_NAME",
        "数据库维护/$LEDGER_NAME",
    )

    /** 峰值场景：081 §二 + 072 §二 口径，非梗位不取库。 */
    private val PEAK_SCENES = listOf("痛苦", "深沉", "隆重", "生死", "告白")

    /** 条目行识别：markdown 列表项与表格数据行。 */
    /**
     * 条目行识别：无序列表 `- `/`* `、**有序列表 `1. `**、markdown 表格数据行。
     * 有序列表这一档 2026-12-08 实测补上——判例库/润色十则、084 参考手法库通篇是
     * `1. 2. 3.` 写法，漏掉它们会让这两个库 query 永远返回空、stats 报 1 条，
     * 等于工具在这两个库上直接失效。要求点后必须有空格，所以 `2026.12.03` 不会误命中。
     */
    private val ITEM_LINE = Regex("^\\s*(?:[-*]\\s+\\S|\\d+\\.\\s+\\S|\\|[^|-].*\\|)\\s*")

    private val STALE_MARK = "疑似过气"

    fun definition(): AgentToolDefinition = AgentToolDefinition(
        name = NAME,
        description = "词库取用工具（只读词库，零 token 秒回）。词库本体在工作区 " +
            "${LEX_PARENTS.first()}/$LEX_DIR_NAME/ 下，本工具不改它一个字。" +
            "action=list 列分区与库（每库条目数）；" +
            "action=query 按 库名/角色/戏型/关键词 取词，**一次只开一库、最多 $MAX_TAKE 条**，" +
            "禁用行不返回，peak=true（痛苦/深沉/隆重/生死/告白等峰值）直接返回空并说明理由；" +
            "action=mark 记「第几章用了哪条」到账本，同一条已在别的章用过时告警——" +
            "这是 081「同梗不跨章重复」唯一可执行的实现；" +
            "action=stats 库体检：各库条目数、从未被取用数、疑似过气未处理数、距上次刷新天数。" +
            "项目根目录默认 ${NovelTools.DEFAULT_PROJECT}。",
        parameters = mapOf(
            "tool_title" to AgentToolParam(
                "string",
                "A concise 5-10 word summary of what this tool call does, shown to the user. Use the same language as the user.",
            ),
            "action" to AgentToolParam("string", "Operation to perform", enumValues = ACTIONS),
            "project_path" to AgentToolParam(
                "string",
                "小说项目根目录（默认 ${NovelTools.DEFAULT_PROJECT}）。必须是 /var/minis/ 下的路径。",
            ),
            "library" to AgentToolParam(
                "string",
                "库名或其一部分（如 016_热梗词库 / 苏晚 / 打脸爽点 / 对话）。query 传了就只开这一库；" +
                    "mark 必填，用来定位条目出自哪库。",
            ),
            "keyword" to AgentToolParam(
                "string",
                "query 用：在条目原文里做包含匹配（可选）。",
            ),
            "role" to AgentToolParam(
                "string",
                "query 用：角色名，匹配 角色语态/ 下的库（可选）。",
            ),
            "scene" to AgentToolParam(
                "string",
                "query 用：戏型，匹配 场景词库/ 下的库，如 打脸爽点 / 修罗场 / 病娇占有（可选）。",
            ),
            "limit" to AgentToolParam(
                "integer",
                "query 用：最多返回几条，默认 $MAX_TAKE，**上限 $MAX_TAKE**（081 §五）。",
            ),
            "peak" to AgentToolParam(
                "boolean",
                "query 用：本场是不是峰值（痛苦/深沉/隆重/生死/告白）。为真时不返回任何词并说明理由。",
            ),
            "chapter" to AgentToolParam(
                "string",
                "mark 必填：章号（如 第007章 或 7）。写进账本用于跨章重复判断。",
            ),
            "term" to AgentToolParam(
                "string",
                "mark 必填：本章实际用了哪条（尽量抄条目原文的关键片段，便于回查）。",
            ),
            "skip_reason" to AgentToolParam(
                "string",
                "mark 可选：本轮没用某库/某词的原因，一并记进账本（081 附一要求留「没收几条及原因」）。",
            ),
        ),
        required = listOf("tool_title", "action"),
        propertyOrdering = listOf(
            "tool_title", "action", "project_path", "library", "keyword",
            "role", "scene", "limit", "peak", "chapter", "term", "skip_reason",
        ),
    )

    fun execute(argsJson: String, sessionId: String, context: Context): ToolExecutionResult {
        val args = runCatching { JSONObject(argsJson) }.getOrElse { JSONObject() }
        val toolTitle = args.optString("tool_title", "")
        val action = args.optString("action", "").trim().lowercase(Locale.US)
        val project = NovelEnhanceSupport.resolveProjectDir(args, sessionId, context)
            ?: return ToolExecutionResult(
                "Error: 项目目录解析失败——${NovelEnhanceSupport.projectPathArg(args)} 没有对应的挂载。",
                false,
                toolTitle = toolTitle,
            )
        val lexRoot = lexDir(project)
            ?: return ToolExecutionResult(
                "Error: 找不到词库目录（试过 ${LEX_PARENTS.joinToString(" / ")} + $LEX_DIR_NAME）。" +
                    "这本书要是还没有词造数据库，先按 081 建库，别在这里猜。",
                false,
                toolTitle = toolTitle,
            )
        return when (action) {
            "list" -> list(lexRoot, toolTitle)
            "query" -> query(args, lexRoot, project, toolTitle)
            "mark" -> mark(args, project, toolTitle)
            "stats" -> stats(lexRoot, project, toolTitle)
            else -> ToolExecutionResult(
                "Error: Unknown action '$action'. Valid: ${ACTIONS.joinToString("/")}",
                false,
                toolTitle = toolTitle,
            )
        }
    }

    // ─────────────────────────── list ───────────────────────────

    private fun list(lexRoot: File, toolTitle: String): ToolExecutionResult {
        val libs = libraries(lexRoot)
        if (libs.isEmpty()) {
            return ToolExecutionResult("词库目录存在但没有任何 .md：${lexRoot.name}", false, toolTitle = toolTitle)
        }
        val sb = StringBuilder("词库清单（${lexRoot.name}，共 ${libs.size} 库）：\n")
        libs.forEach { (label, file) ->
            sb.append("  ").append(label).append(" — ")
                .append(items(file).size).append(" 条")
            refreshMark(file)?.let { sb.append(" · 上次刷新 ").append(it) }
            sb.append('\n')
        }
        sb.append("取用走 action=query：一次只开一库，最多 ").append(MAX_TAKE).append(" 条。")
        return ToolExecutionResult(sb.toString(), true, toolTitle = toolTitle)
    }

    // ─────────────────────────── query ───────────────────────────

    private fun query(
        args: JSONObject,
        lexRoot: File,
        project: File,
        toolTitle: String,
    ): ToolExecutionResult {
        if (args.optBoolean("peak", false)) {
            return ToolExecutionResult(
                "本轮不取库：峰值场景（${PEAK_SCENES.joinToString("·")}）不搜热梗、不塞段子，" +
                    "口径同 081 §二 / 072 §二。峰值之后可以用生活反应收束，但那不是梗位。",
                true,
                toolTitle = toolTitle,
            )
        }
        val lib = args.optString("library", "").trim().ifEmpty { null }
        val role = args.optString("role", "").trim().ifEmpty { null }
        val scene = args.optString("scene", "").trim().ifEmpty { null }
        val kw = args.optString("keyword", "").trim().ifEmpty { null }
        val cap = args.optInt("limit", MAX_TAKE).coerceIn(1, MAX_TAKE)

        // 081 §五「一次只开一个库」：没给库名时不猜，把候选列出来让调用方选一个。
        if (lib == null && role == null && scene == null) {
            return ToolExecutionResult(
                "query 需要 library / role / scene 三者之一——081 §五规定一次只开一库，" +
                    "这里不替你猜默认库。可开的库见 action=list。",
                false,
                toolTitle = toolTitle,
            )
        }
        val wanted = libraries(lexRoot).filter { (label, _) ->
            when {
                lib != null -> label.contains(lib, ignoreCase = true)
                role != null -> label.contains("角色语态") && label.contains(role, ignoreCase = true)
                else -> label.contains("场景词库") && label.contains(scene!!, ignoreCase = true)
            }
        }
        if (wanted.isEmpty()) {
            return ToolExecutionResult(
                "没有匹配到库。现有：${libraries(lexRoot).joinToString("、") { it.first }}",
                false,
                toolTitle = toolTitle,
            )
        }
        if (wanted.size > 1 && lib == null) {
            return ToolExecutionResult(
                "命中多个库（${wanted.joinToString("、") { it.first }}），" +
                    "一次只开一库——请指定 library 再来一次。",
                false,
                toolTitle = toolTitle,
            )
        }

        val used = ledger(project)
        val (label, file) = wanted.first()
        val all = items(file)
        val banned = all.count { it.second.contains("禁用") }
        val pool = all
            .filter { !it.second.contains("禁用") }
            .filter { kw == null || it.second.contains(kw, ignoreCase = true) }
        if (pool.isEmpty()) {
            return ToolExecutionResult(
                "库「$label」里没有匹配「$kw」的可用条目" +
                    if (banned > 0) "（另有 $banned 条标了禁用，已跳过）" else "",
                true,
                toolTitle = toolTitle,
            )
        }
        val picked = pool.take(cap)
        val sb = StringBuilder()
        sb.append("库：").append(label).append("（共 ").append(all.size).append(" 条")
        if (banned > 0) sb.append("，禁用 ").append(banned).append(" 条已跳过")
        sb.append("）\n取用 ").append(picked.size).append(" 条：\n")
        picked.forEach { (lineNo, text) ->
            sb.append("  · L").append(lineNo).append(' ').append(clip(text)).append('\n')
            val history = used.filter { it.library == label && matchesTerm(it.term, text) }
                .map { it.chapter }
                .distinct()
            if (history.isNotEmpty()) {
                sb.append("      ⚠ 已用过：").append(history.joinToString("、")).append("——同梗不跨章重复\n")
            }
        }
        sb.append("按 081 §四：先定功能、再定梗型、最后才落词；只取「型」，不整句照搬。")
        return ToolExecutionResult(sb.toString(), true, toolTitle = toolTitle)
    }

    // ─────────────────────────── mark ───────────────────────────

    private fun mark(args: JSONObject, project: File, toolTitle: String): ToolExecutionResult {
        val chapterRaw = args.optString("chapter", "").trim()
        val term = args.optString("term", "").trim()
        val library = args.optString("library", "").trim()
        val chapter = chapterRegex.find(chapterRaw)?.groupValues?.get(1)?.toIntOrNull()
        if (chapter == null || chapter <= 0) {
            return ToolExecutionResult("mark 需要 chapter（如 第007章 或 7）", false, toolTitle = toolTitle)
        }
        if (term.isEmpty() || library.isEmpty()) {
            return ToolExecutionResult("mark 需要 library 与 term 两个参数", false, toolTitle = toolTitle)
        }
        val file = ledgerFile(project)
        val prior = ledger(project).filter { it.library == library && matchesTerm(it.term, term) }
        val reason = args.optString("skip_reason", "").trim().ifEmpty { null }
        val today = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
        // [T-audit] 先只格式化章号再拼词条：词条/备注里带 `%`（如「100%」）时，旧写法整串
        // 走 String.format 会直接抛异常，这一条记不上。
        val line = "- $today · 第${"%03d".format(chapter)}章 · $library · $term" +
            (if (reason != null) " · 备注：$reason" else "")
        runCatching {
            file.parentFile?.mkdirs()
            val head = if (!file.exists()) {
                "# 词库使用记录\n\n> 由 `novel_lexicon action=mark` 追加，只加不改不删。" +
                    "用途：081「同梗不跨章重复」「网词每章≤2」的记账依据。\n\n"
            } else {
                ""
            }
            file.appendText(head + line + "\n")
        }.onFailure {
            return ToolExecutionResult("Error: 账本写入失败——${it.message}", false, toolTitle = toolTitle)
        }
        val dup = prior.filter { it.chapter != chapter }.map { it.chapter }.distinct()
        val inChapter = prior.count { it.chapter == chapter }
        val sb = StringBuilder("已记账：").append(line.drop(2)).append('\n')
        if (dup.isNotEmpty()) {
            sb.append("⚠ 跨章重复：这条已在 ").append(dup.joinToString("、")).append(" 用过。")
                .append("081 §7.4 同梗不跨章——换个说法或换库。\n")
        }
        if (inChapter >= 2) {
            sb.append("⚠ 本章已记 ").append(inChapter).append(" 条，081 §五「网词每章至多两个」到顶了。\n")
        }
        if (dup.isEmpty() && inChapter < 2) sb.append("无重复告警。")
        return ToolExecutionResult(sb.toString(), true, toolTitle = toolTitle)
    }

    // ─────────────────────────── stats ───────────────────────────

    private fun stats(lexRoot: File, project: File, toolTitle: String): ToolExecutionResult {
        val libs = libraries(lexRoot)
        val used = ledger(project)
        val usedKeys = used.map { it.library to it.term }.toSet()
        val sb = StringBuilder("词库体检\n")
        var never = 0
        var stale = 0
        var total = 0
        libs.forEach { (label, file) ->
            val items = items(file)
            total += items.size
            val staleHere = items.count { it.second.contains(STALE_MARK) }
            stale += staleHere
            val usedHere = used.count { it.library == label }
            val cold = items.count { e -> !usedKeys.any { (l, t) -> l == label && matchesTerm(t, e.second) } }
            never += cold
            if (items.isNotEmpty()) {
                sb.append("  ").append(label).append("：").append(items.size).append(" 条")
                    .append(" · 取用 ").append(usedHere).append(" 次")
                    .append(" · 从未用过 ").append(cold)
                if (staleHere > 0) sb.append(" · 疑似过气 ").append(staleHere)
                refreshMark(file)?.let { sb.append(" · 刷新于 ").append(it) }
                sb.append('\n')
            }
        }
        sb.append("合计 ").append(total).append(" 条 · 账本 ").append(used.size).append(" 条记录")
        if (never > 0) sb.append(" · **从未用过的 ").append(never).append(" 条**（刷库轮该清的就是这些）")
        if (stale > 0) sb.append(" · 标了疑似过气 ").append(stale).append(" 条未处理")
        val days = lastRefreshDays(lexRoot)
        if (days != null) {
            sb.append("\n距最近一次刷新 ").append(days).append(" 天——")
                .append(if (days < 14) "不足 14 天，按 081 附一现在不该刷库。" else "已满 14 天，可以刷库了。")
        } else {
            sb.append("\n没找到「上次刷新」日期，刷库轮记得补上。")
        }
        return ToolExecutionResult(sb.toString(), true, toolTitle = toolTitle)
    }

    // ─────────────────────────── 内部 ───────────────────────────

    private val chapterRegex = Regex("(\\d+)")

    /** 库清单：顶层 .md 算「库名」，子目录里的 .md 算「子目录/库名」，门牌排除。 */
    private fun libraries(lexRoot: File): List<Pair<String, File>> {
        val out = mutableListOf<Pair<String, File>>()
        lexRoot.listFiles()?.sortedBy { it.name }?.forEach { f ->
            if (f.isFile && f.name.endsWith(".md") && !f.name.contains("_子路由")) {
                out.add(f.nameWithoutExtension to f)
            }
            if (f.isDirectory) {
                f.listFiles()?.sortedBy { it.name }?.forEach { g ->
                    if (g.isFile && g.name.endsWith(".md") && !g.name.contains("_子路由")) {
                        out.add("${f.name}/${g.nameWithoutExtension}" to g)
                    }
                }
            }
        }
        return out
    }

    private fun lexDir(project: File): File? =
        LEX_PARENTS.map { File(project, "$it/$LEX_DIR_NAME") }.firstOrNull { it.isDirectory }

    /** 条目行 = markdown 列表项或表格数据行；带行号返回，便于模型回到原文核对。 */
    private fun items(file: File): List<Pair<Int, String>> {
        val text = NovelEnhanceSupport.readTextOrNull(file) ?: return emptyList()
        return text.lines().mapIndexedNotNull { idx, line ->
            val t = line.trim()
            if (t.isEmpty() || !ITEM_LINE.matches(line) || t.startsWith("|--")) return@mapIndexedNotNull null
            if (t.contains("文件卡") || t.startsWith("| 项") || t.startsWith("|---")) return@mapIndexedNotNull null
            (idx + 1) to t
        }
    }

    private fun refreshMark(file: File): String? {
        val text = NovelEnhanceSupport.readTextOrNull(file) ?: return null
        val m = Regex("上次刷新[^0-9]{0,8}(\\d{4}-\\d{2}-\\d{2})").find(text)
        return m?.groupValues?.get(1)
    }

    private fun lastRefreshDays(lexRoot: File): Int? {
        val dates = libraries(lexRoot).mapNotNull { (_, f) -> refreshMark(f) }
            .mapNotNull { runCatching { SimpleDateFormat("yyyy-MM-dd", Locale.US).parse(it)?.time }.getOrNull() }
        val newest = dates.maxOrNull() ?: return null
        return ((System.currentTimeMillis() - newest) / 86_400_000L).toInt()
    }

    /**
     * 账本位置：旧位置有现成账本就接着用；否则放在项目中枢根下（词库目录的上一层）。
     * 找不到词库时按第一个存在的项目中枢目录算，都没有就用新模板名 `01_项目中枢`。
     */
    internal fun ledgerFile(project: File): File {
        LEGACY_LEDGER_RELS.map { File(project, it) }.firstOrNull { it.isFile }?.let { return it }
        val hub = lexDir(project)?.parentFile
            ?: LEX_PARENTS.map { File(project, it) }.firstOrNull { it.isDirectory }
            ?: File(project, LEX_PARENTS.first())
        return File(hub, LEDGER_NAME)
    }

    /** 账本记录：(日期, 章号, 库, 条目)。 */
    private fun ledger(project: File): List<Quad> {
        val file = ledgerFile(project)
        if (!file.isFile) return emptyList()
        val text = NovelEnhanceSupport.readTextOrNull(file) ?: return emptyList()
        return text.lines().mapNotNull { line ->
            if (!line.trimStart().startsWith("- ")) return@mapNotNull null
            val parts = line.trim().removePrefix("- ").split("·").map { it.trim() }
            if (parts.size < 4) return@mapNotNull null
            val ch = chapterRegex.find(parts[1])?.groupValues?.get(1)?.toIntOrNull() ?: return@mapNotNull null
            Quad(parts[0], ch, parts[2], parts[3].substringBefore(" · 备注：").trim())
        }
    }

    /** 条目原文与账本里的简写互相包含就算同一条——账本存的是模型抄的片段，不做假精确。 */
    private fun matchesTerm(recorded: String, itemLine: String): Boolean {
        val a = recorded.trim().trim('`', '*', '「', '」', '"', '\'')
        val b = itemLine.trim().trim('-', '*', '·', ' ')
        if (a.isEmpty() || b.isEmpty()) return false
        return a.contains(b, ignoreCase = true) || b.contains(a, ignoreCase = true)
    }

    private fun clip(s: String): String = if (s.length <= 120) s else s.take(120) + "…"

    /** 账本一行的字段名是 date/chapter/library/term——**不是** first/second/third/fourth，别按 Triple 的习惯写。 */
    private data class Quad(val date: String, val chapter: Int, val library: String, val term: String)
}
