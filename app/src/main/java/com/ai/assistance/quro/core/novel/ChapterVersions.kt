package com.ai.assistance.quro.core.novel

import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * [T-novel-undo] 改稿能撤回：正文每次被覆盖之前，先把旧版存一份，随时能退回去。
 *
 * 存哪儿：本书 `草稿/改稿前/`（旧库 `05_草稿/改稿前/`），文件名
 * `<章节名>__<原因>__<yyyyMMdd_HHmmss>.txt`。放在书里而不是软件私有目录，
 * 是因为书是用户自己的文件夹——换手机、拷走整本书，历史版本跟着走。
 *
 * 只加不删：这里从不删除任何旧版（和「删除必先备份」同一条规矩）。
 * 润色工具以前留在 `草稿/` 根下的 `<章节名>_润色前_…`、`<章节名>_备份_…`
 * 也一并算作这一章的历史版本，用户在一个地方就能看全。
 */
object ChapterVersions {

    const val DIR = "改稿前"
    private val DRAFT_DIRS = listOf("草稿", "05_草稿")
    private const val SEP = "__"
    private val LEGACY_MARKERS = listOf("_润色前_", "_备份_")

    /** 常用的原因标签（写进文件名，给人看的）。 */
    const val REASON_AI = "AI改写前"
    const val REASON_EDITOR = "手动编辑前"
    const val REASON_EXTERNAL = "被别处改动"
    const val REASON_RESTORE = "恢复前"

    data class Version(
        val file: File,
        /** 给人看的原因（AI改写前 / 手动编辑前 / 润色前 …）。 */
        val reason: String,
        val savedAt: Long,
        val chars: Int,
    )

    /** 本书的草稿目录（新库 `草稿/`，旧库 `05_草稿/`；都没有时用 `草稿/`）。 */
    fun draftDir(projectDir: File): File =
        DRAFT_DIRS.map { File(projectDir, it) }.firstOrNull { it.isDirectory } ?: File(projectDir, DRAFT_DIRS.first())

    fun versionsDir(projectDir: File): File = File(draftDir(projectDir), DIR)

    /**
     * 把 [chapter] 现在的内容存成一个旧版。章节不存在或是空的就不存（没东西可丢），返回 null；
     * 和最近一个旧版一字不差时也不重复存，返回那个已有的旧版。失败抛 [IOException]——
     * 调用方必须中止覆盖：旧版没存下来就不许动正文。
     */
    @Throws(IOException::class)
    fun snapshot(projectDir: File, chapter: File, reason: String): File? {
        if (!chapter.isFile) return null
        val current = chapter.readText(Charsets.UTF_8)
        if (current.isBlank()) return null
        scan(projectDir, chapter).firstOrNull()?.let { (latest, _) ->
            val same = runCatching { latest.readText(Charsets.UTF_8) == current }.getOrDefault(false)
            if (same) return latest
        }
        val dir = versionsDir(projectDir)
        if (!dir.isDirectory && !dir.mkdirs() && !dir.isDirectory) {
            throw IOException("无法创建旧版目录：${dir.path}")
        }
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val safeReason = reason.replace(Regex("""[/\\:*?"<>|\s]"""), "").ifEmpty { "改动前" }
        val target = NovelFileSafety.uniqueFile(dir, "${chapter.nameWithoutExtension}$SEP$safeReason$SEP$stamp", "txt")
        NovelFileSafety.replaceText(target, current)
        return target
    }

    /** [chapter] 的全部旧版，最新的在前（会读每份旧版算字数，别在主线程调）。 */
    fun list(projectDir: File, chapter: File): List<Version> =
        scan(projectDir, chapter).map { (f, reason) -> Version(f, reason, f.lastModified(), charsOf(f)) }

    /** 只看文件名和时间，不读内容：(文件, 原因)，最新的在前。 */
    private fun scan(projectDir: File, chapter: File): List<Pair<File, String>> = scanStem(projectDir, chapter.nameWithoutExtension)

    private fun scanStem(projectDir: File, stem: String): List<Pair<File, String>> {
        val out = mutableListOf<Pair<File, String>>()
        versionsDir(projectDir).listFiles()?.forEach { f ->
            if (!f.isFile || !f.name.startsWith(stem + SEP)) return@forEach
            out += f to f.nameWithoutExtension.removePrefix(stem + SEP).substringBefore(SEP)
        }
        draftDir(projectDir).listFiles()?.forEach { f ->
            if (!f.isFile || !f.name.startsWith(stem)) return@forEach
            val rest = f.name.removePrefix(stem)
            val marker = LEGACY_MARKERS.firstOrNull { rest.startsWith(it) } ?: return@forEach
            out += f to marker.trim('_')
        }
        return out.sortedWith(
            compareByDescending<Pair<File, String>> { it.first.lastModified() }.thenByDescending { it.first.name },
        )
    }

    /**
     * [T-novel-chapter-reorder] 文件名是 [stem] 的那一章现有的全部旧版文件（只看名字，不读内容）。
     * 章节改名 / 换序号前先拿到这份清单，改完再交给 [moveHistory]。
     */
    fun historyFiles(projectDir: File, stem: String): List<File> = scanStem(projectDir, stem).map { it.first }

    /**
     * [T-novel-chapter-reorder] 章节文件从 [oldStem] 改名成 [newStem] 之后，把它的旧版文件名前缀跟着改，
     * 历史版本继续挂在这一章下面（以前改章名后，旧版还在草稿目录里，但界面上就找不到了）。
     *
     * 不覆盖任何已有文件：目标名被占就加 `_2`、`_3`。单个文件改不动就跳过（它还在草稿目录里，不丢），
     * 返回改成功的个数。
     */
    fun moveHistory(files: List<File>, oldStem: String, newStem: String): Int {
        if (oldStem == newStem) return 0
        var moved = 0
        for (f in files) {
            if (!f.isFile || !f.name.startsWith(oldStem)) continue
            val rest = f.name.removePrefix(oldStem)
            var target = File(f.parentFile, newStem + rest)
            if (target.exists()) {
                val ext = f.extension
                if (ext.isEmpty()) continue
                target = NovelFileSafety.uniqueFile(f.parentFile, newStem + rest.removeSuffix(".$ext"), ext)
            }
            if (f.renameTo(target)) moved++
        }
        return moved
    }

    /**
     * 用旧版 [version] 顶替 [chapter]。顶替前先把现在的内容也存一份（原因「恢复前」），
     * 所以恢复本身也能再撤回。[version] 必须是这本书草稿目录里的文件。
     */
    @Throws(IOException::class)
    fun restore(projectDir: File, chapter: File, version: File): File? {
        if (!NovelFileSafety.isInside(draftDir(projectDir), version) || !version.isFile) {
            throw IOException("这份旧版不在本书的草稿目录里：${version.name}")
        }
        val text = version.readText(Charsets.UTF_8)
        if (text.isBlank()) throw IOException("这份旧版是空的，不拿它覆盖正文：${version.name}")
        val saved = snapshot(projectDir, chapter, REASON_RESTORE)
        NovelFileSafety.replaceText(chapter, text)
        return saved
    }

    /** 按文件名找这一章的某个旧版；[name] 为空时取最新一个。 */
    fun find(projectDir: File, chapter: File, name: String?): Version? {
        val all = list(projectDir, chapter)
        if (name.isNullOrBlank()) return all.firstOrNull()
        val n = name.trim().substringAfterLast('/')
        return all.firstOrNull { it.file.name == n || it.file.nameWithoutExtension == n }
    }

    /** 相对本书根目录的路径（给人看）。 */
    fun relPath(projectDir: File, f: File): String {
        val root = projectDir.absolutePath.trimEnd(File.separatorChar) + File.separator
        val abs = f.absolutePath
        return if (abs.startsWith(root)) abs.removePrefix(root).replace(File.separatorChar, '/') else f.name
    }

    private fun charsOf(f: File): Int = runCatching { f.readText(Charsets.UTF_8).length }.getOrDefault(0)
}
