package com.ai.assistance.quro.core.novel

import java.io.File
import java.nio.file.Files

/**
 * [T-novel-workspace-sections] 工作区板块页的数据层：把一本书的项目目录读成一棵**只读**的树。
 *
 * ## 是什么
 * 一本书 = 工作区里的一个项目目录（见 [WorkspaceNovelLibrary]）。目录里除了 `正文/`，
 * 还有 `000_项目中枢/`、`001_核心资料库/` 这些"板块"：设定、大纲、剧情记忆、精修规则、词库……
 * 以前这些只有 AI 工具在读写，用户在软件里看不见。这一层让界面也能看见同一份文件。
 *
 * ## 刻意不做的事
 * - **不写任何东西**：第一版只看。改资料走 AI 或用户自己的文件管理器，软件这里不开写口子。
 * - **不列正文**：`正文/` 由章节目录页负责（有序号、字数、改名守卫），这里只放一个指针，
 *   免得同一批文件出现两个入口、两套规矩。
 * - **不猜内容**：只看文件名与大小，不解析 Markdown，不判断"写没写完"。
 *
 * ## 排序
 * 与章节一致：先按文件名里的第一个数字（`005_项目核心` 排在 `012_场景卡` 前），
 * 没有数字的排在有数字的后面，再按名字。补零与否不影响顺序。
 */
object WorkspaceSectionTree {

    /** 树最多往下看几层：模板最深 3 层（`001_核心资料库/支线/支线故事/`），留一层余量。 */
    const val MAX_DEPTH = 4

    /** 单个目录最多列多少项：防止有人把几千个文件的备份夹放进来把页面拖死。 */
    const val MAX_CHILDREN = 300

    /** 能在软件里直接打开看的文本文件后缀。 */
    private val TEXT_EXTENSIONS = setOf("md", "txt", "markdown", "json", "yaml", "yml", "csv")

    /** 正文目录的两种叫法，与 [WorkspaceNovelLibrary] 同一口径。 */
    private val TEXT_DIR_NAMES = setOf("正文", "03_正文")

    /**
     * 只读的板块：按目录名认。`词造数据库` 是词库本体，2026-12-08 拍板「数据库板块只读」——
     * 词库只能通过 `novel_lexicon` 取用、记账，界面上要标出来，提醒用户别手改。
     */
    private val READ_ONLY_DIR_NAMES = setOf("词造数据库", NovelDraftBranchStore.DRAFT_BRANCH_DIR)

    data class Node(
        /** 文件或目录名，原样显示。 */
        val name: String,
        /** 相对项目目录的路径（用 `/` 分隔），给查看页定位用。 */
        val relativePath: String,
        val isDirectory: Boolean,
        val depth: Int,
        /** 文件字节数；目录为 0。 */
        val sizeBytes: Long = 0L,
        /** 是不是正文目录（界面上它只做指针，跳章节目录）。 */
        val isTextDir: Boolean = false,
        /** 是不是只读板块（或在只读板块里面）。 */
        val readOnly: Boolean = false,
        /** 能不能在软件里打开看（文本文件）。 */
        val viewable: Boolean = false,
        /** 目录里还有没列出来的项（超过 [MAX_CHILDREN] 或超过 [MAX_DEPTH]）。 */
        val truncated: Boolean = false,
        val children: List<Node> = emptyList(),
    )

    /**
     * 读整棵树。返回的是项目目录**下面**的一层节点（项目目录本身不算一个节点）。
     * 隐藏文件（`.` 开头）一律跳过；`正文/` 只返回一个空的指针节点。
     */
    fun build(projectDir: File): List<Node> {
        if (!projectDir.isDirectory) return emptyList()
        val (nodes, truncatedByCount) = childrenOf(projectDir, projectDir, depth = 0, parentReadOnly = false)
        if (!truncatedByCount) return nodes
        // 根层超限也要明示，不能让用户以为目录就这么多。
        return nodes + Node(
            name = "…（还有更多项未显示，单目录最多列 $MAX_CHILDREN 项）",
            relativePath = "",
            isDirectory = false,
            depth = 0,
            truncated = true,
        )
    }

    /** 返回 (节点列表, 是否因单目录上限截断)。软链接与越界项在列名前就挡掉，不暴露书外元数据。 */
    private fun childrenOf(
        dir: File,
        root: File,
        depth: Int,
        parentReadOnly: Boolean,
    ): Pair<List<Node>, Boolean> {
        val entries = dir.listFiles()
            ?.filterNot { it.name.startsWith(".") }
            ?.filterNot { isSymlink(it) }
            ?.filter { NovelFileSafety.isInside(root, it) }
            ?.sortedWith(entryOrder)
            .orEmpty()
        val nodes = entries.take(MAX_CHILDREN).map { f ->
            val rel = relativePath(f, root)
            if (f.isDirectory) {
                val isText = depth == 0 && f.name in TEXT_DIR_NAMES
                val ro = parentReadOnly || f.name in READ_ONLY_DIR_NAMES
                val tooDeep = depth + 1 >= MAX_DEPTH
                val (kids, kidsTruncated) = if (isText || tooDeep) {
                    emptyList<Node>() to false
                } else {
                    childrenOf(f, root, depth + 1, ro)
                }
                Node(
                    name = f.name,
                    relativePath = rel,
                    isDirectory = true,
                    depth = depth,
                    isTextDir = isText,
                    readOnly = ro,
                    truncated = (!isText && tooDeep && hasVisibleChildren(f, root)) || kidsTruncated,
                    children = kids,
                )
            } else {
                Node(
                    name = f.name,
                    relativePath = rel,
                    isDirectory = false,
                    depth = depth,
                    sizeBytes = f.length(),
                    readOnly = parentReadOnly,
                    viewable = f.extension.lowercase() in TEXT_EXTENSIONS,
                )
            }
        }
        return nodes to (entries.size > MAX_CHILDREN)
    }

    private fun hasVisibleChildren(dir: File, root: File): Boolean =
        dir.listFiles()?.any {
            !it.name.startsWith(".") && !isSymlink(it) && NovelFileSafety.isInside(root, it)
        } == true

    private fun isSymlink(file: File): Boolean = runCatching {
        Files.isSymbolicLink(file.toPath())
    }.getOrDefault(false)

    /**
     * 把查看页传来的相对路径还原成文件，**必须落在项目目录里面**。
     * 路径带 `..`、绝对路径、符号链接跳出去，一律返回 null——查看页只能看这本书自己的文件。
     */
    fun resolveInside(projectDir: File, relativePath: String): File? {
        if (relativePath.isBlank() || relativePath.startsWith("/")) return null
        return runCatching {
            val root = projectDir.canonicalFile
            val target = File(root, relativePath).canonicalFile
            target.takeIf { it.path.startsWith(root.path + File.separator) && it.isFile }
        }.getOrNull()
    }

    /** 先目录后文件；同类里按名字中的数字，再按名字。 */
    private val entryOrder: Comparator<File> = compareBy<File>(
        { !it.isDirectory },
        { numberIn(it.name) ?: Int.MAX_VALUE },
        { it.name },
    )

    private fun numberIn(name: String): Int? =
        Regex("(\\d+)").find(name)?.groupValues?.get(1)?.toIntOrNull()

    private fun relativePath(f: File, root: File): String =
        f.relativeTo(root).invariantSeparatorsPath
}
