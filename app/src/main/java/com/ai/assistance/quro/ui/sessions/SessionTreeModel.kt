package com.ai.assistance.quro.ui.sessions

import com.ai.assistance.quro.data.db.ChatSessionEntity

/**
 * [T-session-tree] 侧边栏会话树的纯逻辑（设计参考 Codex Host `web-thread-tree.md`，Kotlin 重写）。
 *
 * - 树关系只来自委派：子代理会话的 `parent_session_id` 指向派它的对话。
 * - 默认收起；展开一个顶层对话，整棵子树都显示（子代理很少再派子代理，逐级展开只会多点几下）。
 * - 子会话按自己的更新时间倒序，不参与置顶、分组、拖动。
 * - 每级缩进 24dp，最多 3 级，再深用同样的缩进。
 * - 收起时父对话下面一条摘要：子代理数、在跑数、未读数。
 *
 * 全是纯函数，方便单测；成环、父会话丢了这些坏数据都不会死循环。
 */
object SessionTreeModel {

    const val MAX_INDENT_LEVELS = 3

    /** 一行子会话：[depth] 从 1 开始（顶层对话是 0）；[lastFlags] 每一级祖先是不是它那一层的最后一个，画引导线用。 */
    data class Row(
        val session: ChatSessionEntity,
        val depth: Int,
        val isLast: Boolean,
        val lastFlags: List<Boolean>,
    ) {
        val indentLevels: Int get() = depth.coerceAtMost(MAX_INDENT_LEVELS)
    }

    /** 收起时的摘要。 */
    data class Summary(val total: Int, val running: Int, val unread: Int) {
        val isEmpty: Boolean get() = total == 0
    }

    /** 父 id → 直接子会话（按更新时间倒序）。 */
    fun childrenIndex(rows: List<ChatSessionEntity>): Map<String, List<ChatSessionEntity>> =
        rows.asSequence()
            .filter { !it.parentSessionId.isNullOrEmpty() }
            .groupBy { it.parentSessionId!! }
            .mapValues { (_, v) -> v.sortedByDescending { it.updatedAt } }

    /** [rootId] 的全部后代，先序遍历（父在前、子紧跟），带画线信息。成环安全。 */
    fun descendants(rootId: String, index: Map<String, List<ChatSessionEntity>>): List<Row> {
        val out = mutableListOf<Row>()
        val seen = mutableSetOf(rootId)
        fun walk(id: String, depth: Int, flags: List<Boolean>) {
            val kids = index[id].orEmpty().filter { it.id !in seen }
            kids.forEachIndexed { i, child ->
                if (!seen.add(child.id)) return@forEachIndexed
                val last = i == kids.lastIndex
                val childFlags = flags + last
                out += Row(child, depth, last, childFlags)
                walk(child.id, depth + 1, childFlags)
            }
        }
        walk(rootId, 1, emptyList())
        return out
    }

    /** 收起时要显示的摘要；只看后代，不含根自己。 */
    fun summary(
        rootId: String,
        index: Map<String, List<ChatSessionEntity>>,
        running: Set<String>,
        unread: Set<String>,
    ): Summary {
        val all = descendants(rootId, index)
        return Summary(
            total = all.size,
            running = all.count { it.session.id in running },
            unread = all.count { it.session.id in unread },
        )
    }

    /**
     * 列表里这一个顶层对话下面要多占几行：有后代就有 1 行摘要/开关，展开时再加全部后代。
     * 侧边栏算「分组」标题位置时要用，必须和真正画出来的行数一致。
     */
    fun extraRowCount(rootId: String, index: Map<String, List<ChatSessionEntity>>, expanded: Boolean): Int {
        if (index[rootId].isNullOrEmpty()) return 0
        return 1 + if (expanded) descendants(rootId, index).size else 0
    }

    /**
     * 打开某个会话时要展开的顶层祖先（只展开它这一条线，不动别的）。
     * [parentOf]：会话 id → 父 id。找不到父的就当它是顶层。成环安全。
     */
    fun rootAncestorOf(id: String, parentOf: Map<String, String?>): String? {
        var cur = parentOf[id] ?: return null
        val seen = mutableSetOf(id, cur)
        while (true) {
            val p = parentOf[cur]
            if (p.isNullOrEmpty() || p !in parentOf || !seen.add(p)) return cur
            cur = p
        }
    }
}
