package com.ai.assistance.quro.core.novel

import android.content.Context
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/**
 * PenAi 小说数据层（Phase 1）：作品 / 卷 / 章节的 JSON 文件持久化。
 *
 * ## 目录布局（`filesDir/novel/`，与基座 filesDir JSON 风格一致，不引入 Room）
 * ```
 * filesDir/novel/
 * ├── works.json                  # 元数据索引：全部作品 → 卷 → 章节（不含正文）
 * │                                #   结构 {"version":1,"works":[{...,"volumes":[],"chapters":[]}]}
 * └── chapters/
 *     └── {workId}/               # 每作品一个子目录（删作品即整目录删除 = 级联删除）
 *         └── {chapterId}.md      # 章节正文（UTF-8 纯文本/Markdown）
 * ```
 *
 * ## 设计约定
 * - 正文存 `.md` 文件、元数据存 JSON（规划书 §6.4）；杀进程重进后从磁盘完整恢复。
 * - 所有写操作先进 [atomicWrite] 落盘再更新内存索引，崩溃不留半截文件。
 * - 所有公开方法线程安全（内部同一把锁），UI 与后续 AI 工具可并发调用。
 * - Phase 1 不做：8 类资料 / 伏笔 / 关系图 / 记忆（对应目录 materials/outline/memory
 *   在 Phase 3+ 落地，版本号 version 字段为那时的迁移预留）。
 * - 富文本编辑器（:novel-editor，Phase 7）落盘后同样是一个 `.md` 文件，与本层无耦合。
 */
class NovelRepository(
    private val rootDir: File,
    /**
     * [T-novel-workspace-truth] 用来读挂载配置，从而看见工作区里的书。
     * 允许为空：单测与旧调用方只关心私有索引时不需要它，为空时工作区那半边就是空列表。
     */
    private val appContext: android.content.Context? = null,
) {

    private val lock = Any()

    private val indexFile: File get() = File(rootDir, INDEX_NAME)
    private val chaptersRoot: File get() = File(rootDir, CHAPTERS_DIR_NAME)

    // ─────────────────────────── 读 ───────────────────────────

    /** 加载全部作品（含卷/章节元数据）。索引缺失或整体损坏时返回空列表。 */
    fun loadWorks(): List<NovelWork> = synchronized(lock) {
        runCatching {
            if (!indexFile.exists()) return emptyList()
            val text = indexFile.readText(Charsets.UTF_8)
            if (text.isBlank()) return emptyList()
            val arr = JSONObject(text).optJSONArray("works") ?: return emptyList()
            val works = mutableListOf<NovelWork>()
            for (i in 0 until arr.length()) {
                runCatching { arr.getJSONObject(i) }
                    .getOrNull()
                    ?.let { runCatching { NovelWork.fromJson(it) }.getOrNull() }
                    ?.let { works.add(it) }
            }
            works.sortedWith(compareBy({ it.createdAt }, { it.title }))
        }.getOrElse { e ->
            // 索引整体不可解析时不闪退：知识库/会话持久化同款策略——记日志 + 空列表，
            // 用户可在工作台重建结构（正文 .md 文件不受影响，不删用户数据）。
            Log.w(TAG, "loadWorks: 索引损坏，返回空列表", e)
            emptyList()
        }
    }

    /** 读取章节正文；未写过的章节返回空串（文件不存在是正常态，不是错误）。 */
    fun readChapterContent(workId: String, chapterId: String): String {
        // [T-novel-workspace-truth] ws- 前缀的书不在私有索引里，正文就是工作区那个 txt 文件。
        // 读走工作区，写仍只走私有目录——写路径没接之前，绝不让这条线碰用户文件。
        if (workId.startsWith(WORKSPACE_ID_PREFIX)) {
            val dir = WorkspaceNovelLibrary.projectDirFor(workId, workspaceRoots()) ?: return ""
            val f = WorkspaceNovelLibrary.chapterFileFor(dir, chapterId) ?: return ""
            return runCatching { f.readText(Charsets.UTF_8) }.getOrDefault("")
        }
        return synchronized(lock) {
            val f = chapterFile(workId, chapterId)
            if (!f.exists()) "" else runCatching { f.readText(Charsets.UTF_8) }.getOrDefault("")
        }
    }

    /**
     * [T-novel-workspace-truth] 工作区里的书（**只读视图**）。
     *
     * 刻意不并进 [loadWorks]：`loadWorks → loadRawWorks → saveIndex` 这条链会把结果写回
     * `works.json`。把工作区的书混进去，等于把用户目录里的书"抄一份"进软件私有索引——
     * 从此两边各写各的、再也对不上，正是这次要消灭的状态。
     *
     * 所以这里只提供第二份独立事实，合并由界面层显式做（谁显示谁负责合）。
     */
    fun workspaceWorks(): List<NovelWork> =
        WorkspaceNovelLibrary.worksIn(workspaceRoots()).map { w ->
            // [T-novel-font-full] 工作区的书没有 works.json 那一行，文艺字体开关记在应用偏好里。
            val withSerif = if (workspaceSerif(w.id)) w.copy(serifFont = true) else w
            // [T-novel-work-inherit] 工作区书的会话绑定同样记在应用偏好里。
            workspaceBoundSession(w.id)?.let { withSerif.copy(sessionId = it) } ?: withSerif
        }

    /** 先查私有索引，再查工作区；都没有返回 null。给目录页/编辑器找书用。 */
    fun findWorkAny(workId: String): NovelWork? =
        loadWorks().firstOrNull { it.id == workId }
            ?: workspaceWorks().firstOrNull { it.id == workId }

    /**
     * [T-novel-workspace-truth] 工作区的书：章节增删改落到工作区文件。
     *
     * 单独三个函数而不是给原函数加分支，是因为原有那三个是 `= synchronized(lock) { … }`
     * 表达式体，要插分支就得改函数形状、还得准确找到块尾——我试过一次，用字符串切片
     * 找不到块尾直接失败。加独立入口，调用点显式分流，读起来也更容易看出"这是动用户文件的路径"。
     *
     * 全部走 [WorkspaceNovelWriter] 的守卫：不覆盖已有文件、删除必留底、序号不回退。
     */
    fun createWorkspaceChapter(workId: String, title: String): NovelChapter {
        val (root, dir) = WorkspaceNovelLibrary.locate(workId, workspaceRoots())
            ?: throw IllegalArgumentException("工作区里找不到这本书：$workId")
        val r = WorkspaceNovelWriter.createChapter(dir, title)
        if (!r.ok) throw IllegalStateException(r.message)
        val name = r.file?.nameWithoutExtension
        return WorkspaceNovelLibrary.toWork(dir, root).chapters.firstOrNull { it.title == name }
            ?: throw IllegalStateException("新建的章节没能重新读出来：${r.file?.name}")
    }

    fun renameWorkspaceChapter(workId: String, chapterId: String, title: String): NovelChapter {
        val (root, dir) = WorkspaceNovelLibrary.locate(workId, workspaceRoots())
            ?: throw IllegalArgumentException("工作区里找不到这本书：$workId")
        val file = WorkspaceNovelLibrary.chapterFileFor(dir, chapterId)
            ?: throw IllegalArgumentException("工作区里找不到这一章：$chapterId")
        val r = WorkspaceNovelWriter.renameChapter(file, title)
        if (!r.ok) throw IllegalStateException(r.message)
        val name = r.file?.nameWithoutExtension
        return WorkspaceNovelLibrary.toWork(dir, root).chapters.firstOrNull { it.title == name }
            ?: throw IllegalStateException("改名后的章节没能重新读出来：${r.file?.name}")
    }

    /**
     * [T-novel-chapter-reorder] 工作区的书「上移 / 下移」：两章互换文件名里的序号（见
     * [WorkspaceNovelWriter.swapChapterNumbers]）。失败抛异常，消息是给人看的一句话。
     */
    fun swapWorkspaceChapters(workId: String, chapterId: String, otherChapterId: String) {
        val (_, dir) = WorkspaceNovelLibrary.locate(workId, workspaceRoots())
            ?: throw IllegalArgumentException("工作区里找不到这本书：$workId")
        val first = WorkspaceNovelLibrary.chapterFileFor(dir, chapterId)
            ?: throw IllegalArgumentException("工作区里找不到这一章：$chapterId")
        val second = WorkspaceNovelLibrary.chapterFileFor(dir, otherChapterId)
            ?: throw IllegalArgumentException("工作区里找不到这一章：$otherChapterId")
        val r = WorkspaceNovelWriter.swapChapterNumbers(dir, first, second)
        if (!r.ok) throw IllegalStateException(r.message)
    }

    fun deleteWorkspaceChapter(workId: String, chapterId: String): Boolean {
        val (_, dir) = WorkspaceNovelLibrary.locate(workId, workspaceRoots()) ?: return false
        val file = WorkspaceNovelLibrary.chapterFileFor(dir, chapterId) ?: return false
        val r = WorkspaceNovelWriter.deleteChapter(file, dir)
        if (!r.ok) throw IllegalStateException(r.message)
        return true
    }

    /**
     * [T-novel-workspace-truth] 在哪个工作区里建新书。返回 (挂载名, 宿主机目录) 或 null。
     *
     * 只在**没被书本身占用**的挂载点里建（挂载点自己就是项目时不再往里套一层）。
     * 多个候选时优先"已经放了几本书的那个挂载点"——用户的写作目录通常固定，
     * 这样新书跟旧书待在一起，而不是散落到另一个盘。
     */
    fun preferredWorkspaceTarget(context: android.content.Context): Pair<String, File>? =
        workspaceCreateTargets(context).firstOrNull()

    /**
     * 所有可建书的挂载点，**按"已放书的数量"降序**——第一个就是默认目标。
     * 界面有多个候选时可以拿这份列表让用户自己选，不必替他猜。
     */
    fun workspaceCreateTargets(context: android.content.Context): List<Pair<String, File>> {
        val refs = runCatching { WorkspaceMounts.refs(context) }.getOrDefault(emptyList())
            .filterNot { WorkspaceNovelLibrary.isProjectDir(it.hostDir) }
        return refs
            .map { it to WorkspaceNovelLibrary.findProjectDirs(it.hostDir).size }
            .sortedByDescending { it.second }
            .map { it.first.name to it.first.hostDir }
    }

    /**
     * 在工作区里新建一本书：建目录 + 铺内置骨架，最后按工作区规则读回来。
     *
     * 与私有索引的 [createWork] 是两条路：这边不写 works.json，
     * 书就是那个目录本身——用户能自己打开、能改、能备份。
     */
    suspend fun createWorkspaceWork(
        target: Pair<String, File>,
        title: String,
        values: Map<String, String> = emptyMap(),
    ): NovelWork {
        val (mountName, hostDir) = target
        val safe = WorkspaceNovelWriter.sanitizeTitle(title)
        require(safe.isNotEmpty()) { "书名是空的，不能建" }
        val dir = File(hostDir, safe)
        check(!dir.exists()) { "「$safe」这个目录已经存在了，换个书名或先处理它" }
        val ctx = appContext ?: throw IllegalStateException("缺少应用上下文，无法铺目录骨架")
        val result = NovelWorkspaceScaffold.scaffold(ctx, dir, values)
        if (result.refused != null) throw IllegalStateException(result.refused)
        if (result.written == 0) throw IllegalStateException("目录骨架一个文件都没写出来")
        return WorkspaceNovelLibrary.toWork(dir, hostDir).also {
            // mountName 目前只用于日志；id 由相对路径算，不需要它
            android.util.Log.i("NovelRepo", "workspace work created: $mountName/$safe, ${result.written} files")
        }
    }

    /**
     * [T-novel-workspace-sections] 工作区书的项目目录（板块页用）。私有索引里的书没有目录，返回 null。
     */
    fun workspaceProjectDir(workId: String): File? =
        if (!isWorkspaceWork(workId)) null else WorkspaceNovelLibrary.projectDirFor(workId, workspaceRoots())

    /** 这本书是不是来自工作区（界面据此隐藏改名/删除这类写操作）。 */
    fun isWorkspaceWork(workId: String): Boolean = workId.startsWith(WORKSPACE_ID_PREFIX)

    private fun workspacePrefs(): android.content.SharedPreferences? =
        appContext?.getSharedPreferences(WORKSPACE_PREFS, Context.MODE_PRIVATE)

    private fun workspaceSerif(workId: String): Boolean =
        workspacePrefs()?.getBoolean(SERIF_PREF_PREFIX + workId, false) ?: false

    private fun workspaceRoots(): List<File> = appContext?.let { WorkspaceMounts.roots(it) }.orEmpty()

    // ─────────────────────────── 作品 ───────────────────────────

    /**
     * 新建作品（自动带一个默认卷，默认卷名由 UI 层传入以支持本地化）。
     * @param defaultVolumeTitle 默认卷标题（如「第一卷」）
     */
    fun createWork(title: String, genre: String, defaultVolumeTitle: String): NovelWork =
        synchronized(lock) {
            require(title.isNotBlank()) { "作品名不能为空" }
            val now = System.currentTimeMillis()
            val work = NovelWork(
                id = UUID.randomUUID().toString(),
                title = title.trim(),
                genre = genre.trim(),
                createdAt = now,
                updatedAt = now,
            )
            val volume = NovelVolume(
                id = UUID.randomUUID().toString(),
                workId = work.id,
                title = defaultVolumeTitle.trim().ifBlank { "第一卷" },
                order = 0,
                createdAt = now,
                updatedAt = now,
            )
            saveIndex(loadRawWorks() + work.copy(volumes = listOf(volume)))
            work.copy(volumes = listOf(volume))
        }

    /** 删除作品：级联删除其下全部卷、章节元数据与 `chapters/{workId}/` 正文文件。 */
    fun deleteWork(workId: String): Boolean = synchronized(lock) {
        val works = loadRawWorks()
        val target = works.firstOrNull { it.id == workId } ?: return false
        chaptersRoot.resolve(workId).deleteRecursively()
        saveIndex(works.filterNot { it.id == workId })
        Log.i(TAG, "deleteWork: ${target.title}($workId) 级联删除 ${target.chapters.size} 章")
        true
    }

    // ─────────────────────────── 卷 ───────────────────────────

    /** 在作品下新建卷（order 自动排到末尾）。 */
    fun createVolume(workId: String, title: String): NovelVolume = synchronized(lock) {
        require(title.isNotBlank()) { "卷名不能为空" }
        val works = loadRawWorks()
        val idx = works.indexOfFirst { it.id == workId }
        if (idx < 0) throw IllegalArgumentException("作品不存在: $workId")
        val now = System.currentTimeMillis()
        val volume = NovelVolume(
            id = UUID.randomUUID().toString(),
            workId = workId,
            title = title.trim(),
            order = (works[idx].volumes.maxOfOrNull { it.order } ?: -1) + 1,
            createdAt = now,
            updatedAt = now,
        )
        works[idx] = works[idx].copy(
            volumes = works[idx].volumes + volume,
            updatedAt = now,
        )
        saveIndex(works)
        volume
    }

    /** 删除卷：级联删除其下全部章节元数据与正文文件。 */
    fun deleteVolume(workId: String, volumeId: String): Boolean = synchronized(lock) {
        val works = loadRawWorks()
        val idx = works.indexOfFirst { it.id == workId }
        if (idx < 0) return false
        val work = works[idx]
        val doomed = work.chapters.filter { it.volumeId == volumeId }
        if (work.volumes.none { it.id == volumeId }) return false
        doomed.forEach { chapterFile(workId, it.id).delete() }
        val now = System.currentTimeMillis()
        works[idx] = work.copy(
            volumes = work.volumes.filterNot { it.id == volumeId },
            chapters = work.chapters.filterNot { it.volumeId == volumeId },
            updatedAt = now,
        )
        saveIndex(works)
        Log.i(TAG, "deleteVolume: $volumeId 级联删除 ${doomed.size} 章")
        true
    }

    // ─────────────────────────── 章节 ───────────────────────────

    /** 在卷下新建章节（order 自动排到末尾，初值 status=UNWRITTEN）。 */
    fun createChapter(workId: String, volumeId: String, title: String): NovelChapter = synchronized(lock) {
        require(title.isNotBlank()) { "章节名不能为空" }
        val works = loadRawWorks()
        val idx = works.indexOfFirst { it.id == workId }
        if (idx < 0) throw IllegalArgumentException("作品不存在: $workId")
        val work = works[idx]
        if (work.volumes.none { it.id == volumeId }) throw IllegalArgumentException("卷不存在: $volumeId")
        val now = System.currentTimeMillis()
        val chapter = NovelChapter(
            id = UUID.randomUUID().toString(),
            volumeId = volumeId,
            title = title.trim(),
            order = (work.chapters.filter { it.volumeId == volumeId }.maxOfOrNull { it.order } ?: -1) + 1,
            status = NovelChapterStatus.UNWRITTEN,
            wordCount = 0,
            createdAt = now,
            updatedAt = now,
        )
        works[idx] = work.copy(chapters = work.chapters + chapter, updatedAt = now)
        saveIndex(works)
        chapter
    }

    /** 删除章节：元数据 + 正文 `.md` 文件一并删除。 */
    fun deleteChapter(workId: String, chapterId: String): Boolean = synchronized(lock) {
        val works = loadRawWorks()
        val idx = works.indexOfFirst { it.id == workId }
        if (idx < 0) return false
        val work = works[idx]
        if (work.chapters.none { it.id == chapterId }) return false
        chapterFile(workId, chapterId).delete()
        val now = System.currentTimeMillis()
        works[idx] = work.copy(chapters = work.chapters.filterNot { it.id == chapterId }, updatedAt = now)
        saveIndex(works)
        true
    }

    /** [T-novel-undo] 某章的历史版本（最新在前）。只有工作区的书有；其它返回空。 */
    fun chapterVersions(workId: String, chapterId: String): List<ChapterVersions.Version> {
        if (!workId.startsWith(WORKSPACE_ID_PREFIX)) return emptyList()
        val (_, dir) = WorkspaceNovelLibrary.locate(workId, workspaceRoots()) ?: return emptyList()
        val file = WorkspaceNovelLibrary.chapterFileFor(dir, chapterId) ?: return emptyList()
        return ChapterVersions.list(dir, file)
    }

    /**
     * [T-novel-undo] 把某章退回到旧版 [versionFileName]，返回退回后的正文。
     * 退回前当前内容会先存一份，所以这一步本身也能撤回。
     */
    fun restoreChapterVersion(workId: String, chapterId: String, versionFileName: String): String {
        require(workId.startsWith(WORKSPACE_ID_PREFIX)) { "只有工作区里的书有历史版本" }
        val (_, dir) = WorkspaceNovelLibrary.locate(workId, workspaceRoots())
            ?: throw IllegalArgumentException("工作区里找不到这本书：$workId")
        val file = WorkspaceNovelLibrary.chapterFileFor(dir, chapterId)
            ?: throw IllegalArgumentException("工作区里找不到这一章：$chapterId")
        val version = ChapterVersions.find(dir, file, versionFileName)
            ?: throw IllegalArgumentException("找不到这份旧版：$versionFileName")
        ChapterVersions.restore(dir, file, version.file)
        return file.readText(Charsets.UTF_8)
    }

    /**
     * 保存章节正文（原子写 `.md` 文件），并回写元数据：字数、updatedAt。
     *
     * 状态机流转（Phase 1 数据层唯一自动流转，只升不降）：
     * UNWRITTEN + 正文非空 → DRAFT；POLISHING / COMPLETED 保持原状。
     *
     * @return 更新后的章节元数据
     */
    fun writeChapterContent(
        workId: String,
        chapterId: String,
        content: String,
        /**
         * [T-novel-undo] 编辑页上次读到/存下的正文。磁盘上的内容和它对不上，说明编辑页开着的时候
         * 别处（比如 AI）改过这一章：覆盖前先把那一版存进历史版本，谁的字都不丢。null = 不检查。
         */
        expectedOnDisk: String? = null,
        /** [T-novel-undo] 不为 null 时，覆盖前先按这个原因存一份旧版（编辑页每次打开后的第一次保存用）。 */
        snapshotReason: String? = null,
        /**
         * [T-novel-undo] 发现磁盘上的正文和 [expectedOnDisk] 对不上、并已把那一版存进历史版本时回调，
         * 编辑页据此告诉用户「这章刚被别处改过，原版在历史版本里」。
         */
        onExternalChange: (() -> Unit)? = null,
    ): NovelChapter {
        // [T-novel-workspace-truth] 工作区的书直接写它自己的 txt 文件——
        // 绝不回落到私有目录，否则同一章会同时存在两份"真稿"。
        if (workId.startsWith(WORKSPACE_ID_PREFIX)) {
            val roots = workspaceRoots()
            val (root, dir) = WorkspaceNovelLibrary.locate(workId, roots)
                ?: throw IllegalArgumentException("工作区里找不到这本书：$workId")
            val file = WorkspaceNovelLibrary.chapterFileFor(dir, chapterId)
                ?: throw IllegalArgumentException("工作区里找不到这一章：$chapterId")
            if (expectedOnDisk != null) {
                val disk = runCatching { file.readText(Charsets.UTF_8) }.getOrNull()
                if (disk != null && disk != expectedOnDisk) {
                    // 存旧版失败会抛异常、不会往下覆盖（无兜底）；磁盘上是空白时没东西可存，返回 null。
                    if (ChapterVersions.snapshot(dir, file, ChapterVersions.REASON_EXTERNAL) != null) {
                        onExternalChange?.invoke()
                    }
                }
            }
            if (snapshotReason != null) ChapterVersions.snapshot(dir, file, snapshotReason)
            val r = WorkspaceNovelWriter.saveChapter(dir, file, content)
            if (!r.ok) throw IllegalStateException(r.message)
            // 返回重新映射后的章节：字数/时间都从文件本身读回来，界面不用自己算
            val work = WorkspaceNovelLibrary.toWork(dir, root)
            return work.chapters.firstOrNull { it.id == chapterId }
                ?: work.chapters.firstOrNull { it.title == file.nameWithoutExtension }
                ?: throw IllegalStateException("刚保存的章节没能重新读出来：${file.name}")
        }
        return synchronized(lock) {
            val works = loadRawWorks()
            val idx = works.indexOfFirst { it.id == workId }
            if (idx < 0) throw IllegalArgumentException("作品不存在: $workId")
            val work = works[idx]
            val cidx = work.chapters.indexOfFirst { it.id == chapterId }
            if (cidx < 0) throw IllegalArgumentException("章节不存在: $chapterId")
            val old = work.chapters[cidx]
            // 先落正文（用户资产优先），再更新索引
            val f = chapterFile(workId, chapterId)
            f.parentFile?.mkdirs()
            atomicWrite(f, content)
            val now = System.currentTimeMillis()
            val status = if (old.status == NovelChapterStatus.UNWRITTEN && content.isNotBlank()) {
                NovelChapterStatus.DRAFT
            } else {
                old.status
            }
            val updated = old.copy(
                status = status,
                wordCount = countWords(content),
                updatedAt = now,
            )
            val chapters = work.chapters.toMutableList().also { it[cidx] = updated }
            works[idx] = work.copy(chapters = chapters, updatedAt = now)
            saveIndex(works)
            updated
        }
    }

    /**
     * 更新作品元数据（书名 / 类型）。至少传入一项才会产生变更；title 传空白视为无效参数。
     * updatedAt 仅在实际变更时刷新。
     *
     * @return 更新后的作品（含卷/章元数据）
     * @throws IllegalArgumentException 作品不存在
     */
    fun updateWork(workId: String, title: String? = null, genre: String? = null): NovelWork =
        synchronized(lock) {
            val works = loadRawWorks()
            val idx = works.indexOfFirst { it.id == workId }
            if (idx < 0) throw IllegalArgumentException("作品不存在: $workId")
            val old = works[idx]
            val newTitle = title?.trim()?.takeIf { it.isNotBlank() } ?: old.title
            val newGenre = genre?.trim() ?: old.genre
            val now = System.currentTimeMillis()
            val updated = old.copy(title = newTitle, genre = newGenre, updatedAt = now)
            works[idx] = updated
            saveIndex(works)
            updated
        }

    /**
     * 显式设置章节状态（四态机：unwritten/draft/polishing/completed）。
     *
     * 与 [writeChapterContent] 的「只升不降」自动流转不同，本方法供 AI / 用户**显式纠偏**
     * （如把误标 completed 的章节降回 draft），允许任意方向流转；正文 .md 不受影响。
     *
     * @return 更新后的章节元数据
     * @throws IllegalArgumentException 作品或章节不存在
     */
    fun setChapterStatus(workId: String, chapterId: String, status: NovelChapterStatus): NovelChapter =
        synchronized(lock) {
            val works = loadRawWorks()
            val idx = works.indexOfFirst { it.id == workId }
            if (idx < 0) throw IllegalArgumentException("作品不存在: $workId")
            val work = works[idx]
            val cidx = work.chapters.indexOfFirst { it.id == chapterId }
            if (cidx < 0) throw IllegalArgumentException("章节不存在: $chapterId")
            val now = System.currentTimeMillis()
            val updated = work.chapters[cidx].copy(status = status, updatedAt = now)
            val chapters = work.chapters.toMutableList().also { it[cidx] = updated }
            works[idx] = work.copy(chapters = chapters, updatedAt = now)
            saveIndex(works)
            updated
        }

    /** 重命名章节标题（UI 侧滑「重命名」用；标题是章节元数据，正文不受影响）。 */
    fun updateChapterTitle(workId: String, chapterId: String, title: String): NovelChapter =
        synchronized(lock) {
            val works = loadRawWorks()
            val idx = works.indexOfFirst { it.id == workId }
            if (idx < 0) throw IllegalArgumentException("作品不存在: $workId")
            val work = works[idx]
            val cidx = work.chapters.indexOfFirst { it.id == chapterId }
            if (cidx < 0) throw IllegalArgumentException("章节不存在: $chapterId")
            val now = System.currentTimeMillis()
            val updated = work.chapters[cidx].copy(title = title, updatedAt = now)
            val chapters = work.chapters.toMutableList().also { it[cidx] = updated }
            works[idx] = work.copy(chapters = chapters, updatedAt = now)
            saveIndex(works)
            updated
        }

    /** 重命名卷标题（UI 卷行侧滑「改名」用）。 */
    fun updateVolumeTitle(workId: String, volumeId: String, title: String): NovelVolume =
        synchronized(lock) {
            val works = loadRawWorks()
            val idx = works.indexOfFirst { it.id == workId }
            if (idx < 0) throw IllegalArgumentException("作品不存在: $workId")
            val work = works[idx]
            val vidx = work.volumes.indexOfFirst { it.id == volumeId }
            if (vidx < 0) throw IllegalArgumentException("卷不存在: $volumeId")
            val now = System.currentTimeMillis()
            val updated = work.volumes[vidx].copy(title = title, updatedAt = now)
            val volumes = work.volumes.toMutableList().also { it[vidx] = updated }
            works[idx] = work.copy(volumes = volumes, updatedAt = now)
            saveIndex(works)
            updated
        }

    /** 把章节移动到目标卷末尾（order 取目标卷当前最大值 +1）。 */
    fun moveChapterToVolume(workId: String, chapterId: String, targetVolumeId: String): NovelChapter =
        synchronized(lock) {
            val works = loadRawWorks()
            val idx = works.indexOfFirst { it.id == workId }
            if (idx < 0) throw IllegalArgumentException("作品不存在: $workId")
            val work = works[idx]
            if (work.volumes.none { it.id == targetVolumeId }) {
                throw IllegalArgumentException("卷不存在: $targetVolumeId")
            }
            val cidx = work.chapters.indexOfFirst { it.id == chapterId }
            if (cidx < 0) throw IllegalArgumentException("章节不存在: $chapterId")
            val now = System.currentTimeMillis()
            val nextOrder = (work.chapters.filter { it.volumeId == targetVolumeId }.maxOfOrNull { it.order } ?: 0) + 1
            val updated = work.chapters[cidx].copy(volumeId = targetVolumeId, order = nextOrder, updatedAt = now)
            val chapters = work.chapters.toMutableList().also { it[cidx] = updated }
            works[idx] = work.copy(chapters = chapters, updatedAt = now)
            saveIndex(works)
            updated
        }

    /**
     * 卷内重排（打磨-⑨ 拖拽排序）：按给定章节 id 顺序重写该卷内章节的 order。
     *
     * - 只影响本卷章节；列表外的 id 忽略，未列到的章节保持相对顺序追加尾部；
     * - order 规整为 0..n-1；**不更新 updatedAt**（排序不是写作行为，
     *   不能污染「近 7 天字数」等统计）。
     */
    fun reorderChapters(workId: String, volumeId: String, orderedIds: List<String>): Boolean =
        synchronized(lock) {
            val works = loadRawWorks()
            val idx = works.indexOfFirst { it.id == workId }
            if (idx < 0) throw IllegalArgumentException("作品不存在: $workId")
            val work = works[idx]
            val inVolume = work.chapters.filter { it.volumeId == volumeId }.sortedBy { it.order }
            if (inVolume.size < 2) return@synchronized false
            val target = inVolume.map { it.id }
            val wanted = orderedIds.filter { it in target }
            if (wanted.size < 2) return@synchronized false
            val wantedSet = wanted.toSet()
            val reordered = wanted + target.filterNot { it in wantedSet }
            val orderOf = reordered.withIndex().associate { (i, id) -> id to i }
            val chapters = work.chapters.map { ch ->
                val newOrder = orderOf[ch.id] ?: return@map ch
                if (ch.order == newOrder) ch else ch.copy(order = newOrder)
            }
            works[idx] = work.copy(chapters = chapters)
            saveIndex(works)
            true
        }

    /**
     * 卷间重排（目录页「上移 / 下移」）：按给定卷 id 顺序重写本作全部卷的 order。
     *
     * 与 [reorderChapters] 同一套语义：列表外的 id 忽略、未列到的卷按原相对顺序追加尾部、
     * order 规整为 0..n-1、**不更新 updatedAt**（排序不是写作行为）。
     */
    fun reorderVolumes(workId: String, orderedIds: List<String>): Boolean =
        synchronized(lock) {
            val works = loadRawWorks()
            val idx = works.indexOfFirst { it.id == workId }
            if (idx < 0) throw IllegalArgumentException("作品不存在: $workId")
            val work = works[idx]
            if (work.volumes.size < 2) return@synchronized false
            val target = work.volumes.sortedWith(compareBy({ it.order }, { it.createdAt })).map { it.id }
            val wanted = orderedIds.filter { it in target }
            if (wanted.size < 2) return@synchronized false
            val wantedSet = wanted.toSet()
            val reordered = wanted + target.filterNot { it in wantedSet }
            val orderOf = reordered.withIndex().associate { (i, id) -> id to i }
            val volumes = work.volumes.map { v ->
                val newOrder = orderOf[v.id] ?: return@map v
                if (v.order == newOrder) v else v.copy(order = newOrder)
            }
            works[idx] = work.copy(volumes = volumes)
            saveIndex(works)
            true
        }

    // ─────────────────────── 阅读顺序 ───────────────────────

    /**
     * [T-novel-editor-adjacent] 全书的阅读顺序（先卷 order，再章 order，同序按创建时间）。
     *
     * 目录页与编辑器的「上一篇 / 下一篇」共用这一份，避免两处各写一套排序后错位。
     * 只返回 id，正文不碰。
     */
    fun orderedChapterIds(workId: String): List<String> = synchronized(lock) {
        // [T-novel-ui-polish] 以前只查私有索引，工作区的书（现在新建的都是）永远没有上一篇/下一篇。
        val work = findWorkAny(workId) ?: return@synchronized emptyList()
        orderedChapterIds(work)
    }

    /** 已经拿到作品时直接排，省得再扫一遍工作区目录。 */
    fun orderedChapterIds(work: NovelWork): List<String> {
        val volumes = work.volumes.sortedWith(compareBy({ it.order }, { it.createdAt }))
        return volumes.flatMap { volume -> work.chaptersOfVolume(volume.id) }.map { it.id }
    }

    // ─────────────────────── 会话绑定 ───────────────────────

    /**
     * [T-novel-session-binding] 把作品绑定到一个聊天会话。
     *
     * 一个会话只指向一个作品：同一会话若先绑了别的作品，先解绑那个，
     * 否则「从会话打开面板」会出现两个候选，界面只能瞎猜。
     * **不改 updatedAt**——绑定是导航元数据，不算写作，不能污染「近七天字数」。
     */
    fun bindSession(workId: String, sessionId: String): NovelWork = synchronized(lock) {
        val target = sessionId.trim()
        require(target.isNotEmpty()) { "sessionId must not be blank" }
        // [T-novel-work-inherit] 一个会话只指向一本书：两边存储（私有索引 / 工作区偏好）都要清掉旧绑定。
        clearWorkspaceBindingsOf(target)
        if (isWorkspaceWork(workId)) {
            val prefs = workspacePrefs() ?: throw IllegalStateException("缺少应用上下文，无法绑定会话")
            val raw = loadRawWorks()
            if (raw.any { it.sessionId == target }) {
                saveIndex(raw.map { if (it.sessionId == target) it.copy(sessionId = null) else it })
            }
            prefs.edit().putString(BIND_PREF_PREFIX + workId, target).apply()
            // [T-novel-book-rules] 换了书，规矩也要换：下次拼提示前重新读。
            NovelBookRules.invalidate(target)
            appContext?.let { NovelBookRules.prefetch(it, target) }
            // [T-novel-packs] 书里装过写作插件包：在这段对话里打开包里的流派技能。
            // 开技能失败不影响绑定本身（绑定已落盘），只记日志。
            appContext?.let { ctx ->
                workspaceProjectDir(workId)?.let { dir ->
                    runCatching { NovelPacks.applyToSession(ctx, dir, target) }
                        .onFailure { Log.w(TAG, "bindSession: 打开插件包技能失败", it) }
                }
            }
            return@synchronized workspaceWorks().firstOrNull { it.id == workId }
                ?: throw IllegalArgumentException("work not found: $workId")
        }
        val works = loadRawWorks()
        val idx = works.indexOfFirst { it.id == workId }
        require(idx >= 0) { "work not found: $workId" }
        // mapIndexed 返回只读 List，不能按下标赋值；先落成可变副本再改。
        val cleaned = works.mapIndexed { i, work ->
            if (i != idx && work.sessionId == target) work.copy(sessionId = null) else work
        }.toMutableList()
        cleaned[idx] = cleaned[idx].copy(sessionId = target)
        saveIndex(cleaned)
        cleaned[idx]
    }

    /** 解除绑定；作品本来就没绑定时返回 false（幂等，不写盘）。 */
    fun unbindSession(workId: String): Boolean = synchronized(lock) {
        if (isWorkspaceWork(workId)) {
            val prefs = workspacePrefs() ?: return@synchronized false
            if (!prefs.contains(BIND_PREF_PREFIX + workId)) return@synchronized false
            prefs.getString(BIND_PREF_PREFIX + workId, null)?.let { NovelBookRules.invalidate(it) }
            prefs.edit().remove(BIND_PREF_PREFIX + workId).apply()
            return@synchronized true
        }
        val works = loadRawWorks()
        val idx = works.indexOfFirst { it.id == workId }
        if (idx < 0) throw IllegalArgumentException("work not found: $workId")
        if (works[idx].sessionId == null) return@synchronized false
        works[idx] = works[idx].copy(sessionId = null)
        saveIndex(works)
        true
    }

    /** 反查：这个会话当前绑定的是哪个作品（没绑返回 null）。 */
    fun findWorkBySession(sessionId: String): NovelWork? = synchronized(lock) {
        val target = sessionId.trim()
        if (target.isEmpty()) return@synchronized null
        loadWorks().firstOrNull { it.sessionId == target }
            ?: workspaceWorkIdBoundTo(target)?.let { id -> workspaceWorks().firstOrNull { it.id == id } }
    }

    /**
     * [T-novel-work-inherit] 这个会话绑定的工作区书的项目目录（AI 工具算缺省项目路径用）。
     * 没绑、绑的是私有索引里的书、或书目录已经不在了，都返回 null。
     * 子代理的工具拿到的 sessionId 就是父会话的（`fsSessionId`），所以子代理自动继承这本书。
     */
    fun workspaceProjectDirForSession(sessionId: String): File? {
        val id = workspaceWorkIdBoundTo(sessionId.trim()) ?: return null
        return WorkspaceNovelLibrary.projectDirFor(id, workspaceRoots())
    }

    private fun workspaceBoundSession(workId: String): String? =
        workspacePrefs()?.getString(BIND_PREF_PREFIX + workId, null)?.ifBlank { null }

    private fun workspaceWorkIdBoundTo(sessionId: String): String? {
        if (sessionId.isEmpty()) return null
        return workspacePrefs()?.all?.entries
            ?.firstOrNull { it.key.startsWith(BIND_PREF_PREFIX) && it.value == sessionId }
            ?.key?.removePrefix(BIND_PREF_PREFIX)
    }

    private fun clearWorkspaceBindingsOf(sessionId: String) {
        val prefs = workspacePrefs() ?: return
        val stale = prefs.all.entries
            .filter { it.key.startsWith(BIND_PREF_PREFIX) && it.value == sessionId }
            .map { it.key }
        if (stale.isEmpty()) return
        val editor = prefs.edit()
        stale.forEach { editor.remove(it) }
        editor.apply()
    }

    /**
     * [T-novel-literary-font] 设置本书是否启用文艺（衬线）字体。幂等：
     * 值没变就不写盘（字体开关不该刷掉「近七天字数」依赖的 updatedAt）。
     *
     * 这里只改**意愿**，不改字体本体——下载与缓存在
     * [com.ai.assistance.quro.core.novel.NovelFontStore]，由 UI 在用户确认后触发。
     */
    fun setSerifFont(workId: String, enabled: Boolean): Boolean = synchronized(lock) {
        // [T-novel-font-full] 工作区的书：开关是软件自己的显示偏好，不该写进用户的书目录，
        // 也不该为它在私有索引里造一行假书，所以单独记在 SharedPreferences。
        if (isWorkspaceWork(workId)) {
            val prefs = workspacePrefs() ?: throw IllegalStateException("缺少应用上下文，无法保存字体开关")
            if (prefs.getBoolean(SERIF_PREF_PREFIX + workId, false) == enabled) return@synchronized false
            prefs.edit().putBoolean(SERIF_PREF_PREFIX + workId, enabled).apply()
            return@synchronized true
        }
        val works = loadRawWorks()
        val idx = works.indexOfFirst { it.id == workId }
        if (idx < 0) throw IllegalArgumentException("work not found: $workId")
        if (works[idx].serifFont == enabled) return@synchronized false
        works[idx] = works[idx].copy(serifFont = enabled)
        saveIndex(works)
        true
    }

    // ─────────────────────────── 内部 ───────────────────────────

    private fun chapterFile(workId: String, chapterId: String): File =
        chaptersRoot.resolve(workId).resolve("$chapterId.md")

    private fun loadRawWorks(): MutableList<NovelWork> = loadWorks().toMutableList()

    private fun saveIndex(works: List<NovelWork>) {
        val arr = JSONArray()
        works.forEach { arr.put(it.toJson()) }
        val root = JSONObject().apply {
            put("version", INDEX_VERSION)
            put("works", arr)
        }
        rootDir.mkdirs()
        atomicWrite(indexFile, root.toString())
    }

    /** 原子写：先写临时文件再 rename，避免进程被杀时留下半截文件（用户正文资产优先）。 */
    private fun atomicWrite(target: File, content: String) {
        val tmp = File(target.parentFile, "${target.name}.tmp")
        tmp.writeText(content, Charsets.UTF_8)
        if (!tmp.renameTo(target)) {
            // rename 失败（极少见：目标被占用/跨卷）：退回直接覆盖，保证写入不丢
            target.writeText(content, Charsets.UTF_8)
            tmp.delete()
        }
    }

    companion object {
        private const val TAG = "NovelRepo"
        private const val INDEX_NAME = "works.json"
        private const val CHAPTERS_DIR_NAME = "chapters"

        /** 索引格式版本：Phase 3+ 增加资料/伏笔/关系图时递增并做迁移。 */
        const val INDEX_VERSION = 1

        /** 基座约定：数据落 `filesDir/novel/`（同 quro_conversations.json 的 filesDir JSON 风格）。 */
        fun fromContext(context: Context): NovelRepository =
            NovelRepository(File(context.filesDir, "novel"), context.applicationContext)

        /** [T-novel-workspace-truth] 工作区书的 id 前缀，与 [WorkspaceNovelLibrary.workIdFor] 对齐。 */
        const val WORKSPACE_ID_PREFIX = "ws-"

        /** [T-novel-font-full] 工作区书的显示偏好（目前只有文艺字体开关）。 */
        private const val WORKSPACE_PREFS = "novel_workspace_prefs"
        private const val SERIF_PREF_PREFIX = "serif:"

        /** [T-novel-work-inherit] 工作区书 ↔ 会话绑定：键 `bind:<workId>`，值 = 会话 id。 */
        private const val BIND_PREF_PREFIX = "bind:"
    }
}
