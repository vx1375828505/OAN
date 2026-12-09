package com.ai.assistance.quro.core.novel

import android.content.Context
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * [T-novel-book-rules] 本书规矩常驻（对应 Claude Code 的 CLAUDE.md）。
 *
 * 对话绑定了一本书，就把这本书的规矩文件放进系统提示，AI 一开口就知道这本书的文风、禁区、
 * 人设底线，不用用户每次提醒。子代理拿的是父会话 id，所以派出去的手也守同一套规矩。
 *
 * 读哪个文件：书根目录的 `00_项目铁律.md`（主人的书结构里的「唯一总章程」）；没有就退到
 * 规则目录里的 `005_项目核心.md`。都没有就什么也不加。
 *
 * 为什么有缓存：系统提示在主线程上拼（一次发送拼两次），而找书要扫挂载目录。所以这里
 * 只在后台读，拼提示时 [peek] 只拿内存里的结果；进对话时 [prefetch] 先读一次，之后最多
 * 每 [TTL_MS] 刷新一次，用户改了规矩一分钟内生效。
 */
object NovelBookRules {

    const val RULES_FILE = "00_项目铁律.md"
    const val CORE_FILE = "005_项目核心.md"

    /** 放进提示的上限（字符）。规矩写得再长，也别把上下文吃光。 */
    const val MAX_CHARS = 4000

    private const val TTL_MS = 60_000L

    /** [fragment] 规矩那段提示；[shortcuts] 这本书可用的快捷指令（没绑书 = 空）。 */
    private data class Entry(
        val fragment: String?,
        val shortcuts: List<NovelShortcuts.Shortcut>,
        val at: Long,
    )

    private val cache = ConcurrentHashMap<String, Entry>()
    private val inFlight = ConcurrentHashMap.newKeySet<String>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** 拼提示时用：只读内存，不碰磁盘；过期或没读过就在后台刷新，这一次先用旧值（可能是 null）。 */
    fun peek(context: Context, sessionId: String): String? {
        if (sessionId.isBlank()) return null
        val e = cache[sessionId]
        if (e == null || System.currentTimeMillis() - e.at > TTL_MS) prefetch(context, sessionId)
        return e?.fragment
    }

    /**
     * [T-novel-shortcuts] 这段对话可用的快捷指令（输入框 `/` 菜单用）：没绑书 = 空。
     * 同样只读内存，打字时每次按键都会调到。
     */
    fun shortcuts(context: Context, sessionId: String): List<NovelShortcuts.Shortcut> {
        if (sessionId.isBlank()) return emptyList()
        val e = cache[sessionId]
        if (e == null || System.currentTimeMillis() - e.at > TTL_MS) prefetch(context, sessionId)
        return e?.shortcuts.orEmpty()
    }

    /** 进对话时先读一次（后台）。 */
    fun prefetch(context: Context, sessionId: String) {
        if (sessionId.isBlank() || !inFlight.add(sessionId)) return
        val app = context.applicationContext
        scope.launch {
            try {
                val loaded = runCatching { load(app, sessionId) }.getOrNull()
                cache[sessionId] = Entry(loaded?.first, loaded?.second.orEmpty(), System.currentTimeMillis())
            } finally {
                inFlight.remove(sessionId)
            }
        }
    }

    /** 绑书 / 解绑后调用：下次拼提示前重新读。 */
    fun invalidate(sessionId: String) {
        cache.remove(sessionId)
    }

    /** 后台读：(规矩提示, 快捷指令)。没绑书返回 null。 */
    private fun load(context: Context, sessionId: String): Pair<String?, List<NovelShortcuts.Shortcut>>? {
        val dir = NovelRepository.fromContext(context).workspaceProjectDirForSession(sessionId) ?: return null
        val shortcuts = NovelShortcuts.merged(runCatching { NovelShortcuts.fromBook(dir) }.getOrDefault(emptyList()))
        val file = rulesFileOf(dir) ?: return null to shortcuts
        val text = runCatching { file.readText(Charsets.UTF_8) }.getOrNull() ?: return null to shortcuts
        val refs = runCatching { WorkspaceMounts.refs(context) }.getOrDefault(emptyList())
        val sandbox = com.ai.assistance.quro.tools.NovelProjectLocator.sandboxPathFor(file, refs)
        return promptBlock(file.name, text, sandbox) to shortcuts
    }

    /** 这本书的规矩文件：先 `00_项目铁律.md`，再规则目录里的 `005_项目核心.md`。 */
    fun rulesFileOf(projectDir: File): File? {
        File(projectDir, RULES_FILE).takeIf { it.isFile }?.let { return it }
        val hub = com.ai.assistance.quro.tools.NovelTools.resolveDir(
            projectDir, com.ai.assistance.quro.tools.NovelTools.RULE_DIR,
        )
        return File(hub, CORE_FILE).takeIf { it.isFile }
    }

    /** 拼成系统提示里的一段。空文件返回 null；超长截断，并告诉 AI 全文在哪儿。 */
    fun promptBlock(fileName: String, text: String, sandboxPath: String?): String? {
        val body = text.trim()
        if (body.isEmpty()) return null
        val cut = body.length > MAX_CHARS
        return buildString {
            append("<book_rules source=\"").append(fileName).append("\">\n")
            append("这段对话绑定了一本书，下面是这本书的规矩（来自书里的 ").append(fileName).append("）。")
            append("写作、改稿、派活都必须遵守；和别的规则冲突时以它为准，除非用户当场另有吩咐。\n\n")
            append(if (cut) body.take(MAX_CHARS) else body)
            if (cut) {
                append("\n\n（后面还有 ").append(body.length - MAX_CHARS).append(" 字没放进来")
                if (sandboxPath != null) append("，需要时用 file_read 读 ").append(sandboxPath)
                append("。）")
            }
            append("\n</book_rules>")
        }
    }
}
