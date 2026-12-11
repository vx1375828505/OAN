package com.ai.assistance.quro.core.novel

import java.io.File
import java.security.MessageDigest

/**
 * [T-novel-workspace-truth] 工作区目录 → 作品/卷/章 的**只读**映射。
 *
 * ## 为什么要有这一层
 * 主人 2026-12-08 把一件事钉死：**用户在软件里创建一本小说，那本书就在工作区的目录里**。
 * 不是存在软件肚子里的 `filesDir/novel/works.json` + `chapters/{uuid}/{uuid}.md`——那种存法
 * 用户用文件管理器打开什么都看不见（全是 UUID），**不能自己查看、不能自己改、不能备份、
 * 不能拷到电脑上**，而这三件事恰恰是一个写长篇的人每天要做的。
 *
 * 所以"作品"的正确定义是：**工作区里含 `正文/` 的那个目录本身**。
 * 一本书 = 一个目录，AI 工具（`novel_write`）早就按这个在读写了，这一层让软件也读同一个事实。
 *
 * ## 只读，且刻意不做的事
 * - **不写任何东西**：建章、改名、排序这些动作该由谁负责还没定（涉及文件命名规则与
 *   卷的归属），这一层只负责"看得见"。写路径等定完再接，别在读取层里偷偷建目录。
 * - **不猜章节状态**：`UNWRITTEN/DRAFT/POLISHING/COMPLETED` 是软件侧的写作流程元数据，
 *   工作区的 txt 文件名里没有这个信息。这里只用"有没有内容"分 `UNWRITTEN` 与 `DRAFT`，
 *   并且把这层妥协写在代码里，避免以后有人把它当成真实状态去统计。
 * - **不猜卷**：工作区没有"卷"的实体（卷纲在 `02_核心资料库/卷纲/` 下，那是纲不是容器）。
 *   所以映射出**一个合成卷**，章节全挂在它下面。真要多卷，得先定"卷在文件系统里长什么样"。
 *
 * ## id 的算法
 * `"ws-" + sha1(挂载点相对路径) 前 12 位`。用路径哈希而不是目录名，是因为两个挂载点里
 * 可以有同名项目（`小说/小说项目` 与 `备份/小说项目`），名字会撞、路径不会。
 * 前缀 `ws-` 让日志与路由一眼分得清"这是工作区来的书"还是"软件私有目录里的旧书"。
 */
object WorkspaceNovelLibrary {

    /** 正文目录的两种叫法：新约定 `正文/`，存量库 `03_正文/`（与 NovelTools 同一口径）。 */
    private val TEXT_DIRS = listOf("正文", "03_正文")

    /** 超过这个体积就不数字数了（正常章节远到不了，只防异常文件把列表拖死）。 */
    private const val MAX_COUNTED_BYTES = 4L * 1024 * 1024

    /** 合成卷的标题——工作区里没有卷实体，见类注释。 */
    const val SYNTHESIZED_VOLUME_TITLE = "默认卷"

    /** 一个目录是不是"一本书"：看它有没有正文目录。 */
    fun textDirOf(projectDir: File): File? =
        TEXT_DIRS.map { File(projectDir, it) }.firstOrNull { it.isDirectory }

    fun isProjectDir(dir: File): Boolean = textDirOf(dir) != null

    /**
     * 在一个挂载点里找出所有"书"。
     *
     * 三种真实形态都要顾上：
     * - 挂载点本身就是项目（用户直接绑了 `小说项目/`）→ 返回它自己
     * - 挂载点是仓库，书在下一层（`/var/minis/mounts/小说/小说项目/`）→ 返回子目录
     * - 一个挂载点下放了好几本书 → 全部返回，按名字排序，界面顺序稳定
     *
     * 只往下看一层：再深就是"备份/归档"那种嵌套，自动当成书会把历史快照全列出来。
     */
    fun findProjectDirs(mountRoot: File): List<File> {
        if (!mountRoot.isDirectory) return emptyList()
        if (isProjectDir(mountRoot)) return listOf(mountRoot)
        return mountRoot.listFiles()
            ?.filter { it.isDirectory && isProjectDir(it) }
            ?.sortedBy { it.name }
            .orEmpty()
    }

    /**
     * 稳定 id：见类注释里的算法说明。
     *
     * **必须带挂载点身份一起算**，只用相对路径会撞：两个挂载点里各有一个 `小说项目` 时，
     * 相对路径都是 `小说项目`，哈希完全相同——两本不同的书会在界面里合成一本。
     * 这个坑是我自己写的单测 `同名项目在不同挂载点不撞` 抓出来的，不是我想到要防的。
     *
     * 用挂载点名（`小说`、`Ai`）而不是挂载根的绝对路径：根路径会因重新绑定而变，
     * 名字是用户自己起的、跨重绑稳定，id 才不会一重绑就全变、把列表 key 打散。
     */
    fun workIdFor(projectDir: File, mountRoot: File, mountKey: String = mountRoot.name): String =
        "ws-" + sha1Hex("$mountKey/${relativeOf(projectDir, mountRoot)}").take(12)

    /**
     * 把一个工作区项目目录映射成 [NovelWork]。
     *
     * @param mountRoot 该挂载点的根，用来算相对路径（id 与展示路径都靠它）
     */
    fun toWork(projectDir: File, mountRoot: File): NovelWork {
        val workId = workIdFor(projectDir, mountRoot)
        val volumeId = "$workId-v1"
        val chapters = chaptersOf(textDirOf(projectDir), volumeId)
        val stamp = projectDir.lastModified().coerceAtLeast(1L)
        return NovelWork(
            id = workId,
            // 目录名就是书名——用户自己命名的那个，不是软件内部 id。
            // 极端情况（挂载点本身是项目）用挂载点名字，别让书名空着。
            title = projectDir.name.ifBlank { mountRoot.name },
            genre = "",
            createdAt = stamp,
            updatedAt = maxOf(stamp, chapters.maxOfOrNull { it.updatedAt } ?: 0L),
            volumes = listOf(
                NovelVolume(
                    id = volumeId,
                    workId = workId,
                    title = SYNTHESIZED_VOLUME_TITLE,
                    order = 0,
                    createdAt = stamp,
                    updatedAt = stamp,
                ),
            ),
            chapters = chapters,
        )
    }

    /**
     * 用 id 找回 (挂载点, 项目目录)。写路径需要挂载点来重算 id，所以返回成对。
     */
    fun locate(workId: String, mountRoots: List<File>): Pair<File, File>? {
        mountRoots.forEach { root ->
            findProjectDirs(root).forEach { dir ->
                if (workIdFor(dir, root) == workId) return root to dir
            }
        }
        return null
    }

    /** 一次列出多个挂载点里的所有书（顺序=挂载顺序→目录名顺序，界面 key 才稳）。 */
    fun worksIn(mountRoots: List<File>): List<NovelWork> =
        mountRoots.flatMap { root -> findProjectDirs(root).map { toWork(it, root) } }

    /**
     * 用 id 找回它对应的项目目录。
     *
     * 反向查找只能靠重算 id：id 是路径哈希，不可逆。书量级是"几本到几十本"，
     * 重算一次的开销可以忽略，也比另建一份索引文件诚实——**多一个索引就多一个会说谎的地方**。
     */
    fun projectDirFor(workId: String, mountRoots: List<File>): File? {
        mountRoots.forEach { root ->
            findProjectDirs(root).forEach { dir ->
                if (workIdFor(dir, root) == workId) return dir
            }
        }
        return null
    }

    /**
     * 用章节 id 找回正文文件。
     *
     * id 形如 `<workId>-v1-c<序号>`，序号来自文件名里的数字，所以这里按序号匹配。
     * 序号相同的多章（作者手写出过重复号）取文件名排序后的第一个，并在注释里承认这件事，
     * 不假装它不会发生。
     */
    fun chapterFileFor(projectDir: File, chapterId: String): File? {
        val textDir = textDirOf(projectDir) ?: return null
        val n = chapterId.substringAfterLast("-c", "").toIntOrNull() ?: return null
        val files = textDir.listFiles()?.filter { it.isFile && it.name.endsWith(".txt") }.orEmpty()
        return files.sortedBy { it.name }.firstOrNull { numberIn(it.name) == n }
    }

    /**
     * 读 `正文/` 下的 `第NNN章：标题.txt`。
     *
     * 排序按**文件名里的数字**，不按字符串序：补零与否取决于作者习惯，
     * `第9章` 与 `第10章` 用字符串排会颠倒（"1" < "9"），取数字才对。
     * 数字相同或没有数字时，退回按文件名排，保证顺序稳定可复现。
     */
    fun chaptersOf(textDir: File?, volumeId: String): List<NovelChapter> {
        if (textDir == null || !textDir.isDirectory) return emptyList()
        val files = textDir.listFiles()?.filter { it.isFile && it.name.endsWith(".txt") }.orEmpty()
        return files
            .sortedWith(compareBy({ numberIn(it.name) }, { it.name }))
            .mapIndexed { index, f ->
                val stamp = f.lastModified().coerceAtLeast(1L)
                NovelChapter(
                    id = "$volumeId-c${numberIn(f.name).coerceAtLeast(index + 1)}",
                    volumeId = volumeId,
                    title = f.nameWithoutExtension,
                    order = numberIn(f.name).takeIf { it > 0 } ?: (index + 1),
                    // 工作区里没有状态字段：空文件算未写，有内容只算草稿，不当成已完成。
                    status = if (f.length() > 0) NovelChapterStatus.DRAFT else NovelChapterStatus.UNWRITTEN,
                    // 字数真算：以前这里写 0，界面就永远显示"0 字"。
                    // 单章体积是几十 KB 量级，读一次可以接受；超过 4MB 的异常文件跳过，免得列表卡住。
                    wordCount = if (f.length() in 1..MAX_COUNTED_BYTES) {
                        runCatching { countWords(f.readText(Charsets.UTF_8)) }.getOrDefault(0)
                    } else {
                        0
                    },
                    createdAt = stamp,
                    updatedAt = stamp,
                )
            }
    }

    /** 文件名里的第一个数字；没有就返回 0（排到最后由调用方兜底）。 */
    private fun numberIn(name: String): Int =
        Regex("(\\d+)").find(name)?.groupValues?.get(1)?.toIntOrNull() ?: 0

    /** 相对路径：拿不到就退回绝对路径，保证 id 永远算得出来。 */
    private fun relativeOf(dir: File, root: File): String = runCatching {
        val r = root.canonicalPath.trimEnd('/')
        val d = dir.canonicalPath
        if (d.startsWith("$r/")) d.removePrefix("$r/") else d
    }.getOrDefault(dir.absolutePath)

    private fun sha1Hex(text: String): String = runCatching {
        MessageDigest.getInstance("SHA-1").digest(text.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
    }.getOrDefault(text.hashCode().toString(16))
}
