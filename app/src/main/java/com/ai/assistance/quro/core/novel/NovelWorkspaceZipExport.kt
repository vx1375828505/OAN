package com.ai.assistance.quro.core.novel

import android.content.Context
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CancellationException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * 工作区小说只读 ZIP 导出：
 * - [exportProseZip]：仅打包正式正文目录（`正文/` 或 `03_正文/`），保留原文件名、相对目录结构与原始字节。
 * - [exportProjectZip]：仅打包当前作品的项目目录（含正文、资料、设定、草稿、归档），不越出书目录。
 *
 * 严格只读：不修改、不合并、不回写源目录任何文件；不跟随软链接；导出目录禁止位于源目录内。
 * 隐藏文件/目录（如 `.git`）默认不打包；空目录保留为目录条目，保证导入往返不丢结构。
 * 先写临时文件，完成后再原子改名；取消或失败时立刻删除临时文件，不留半成品。
 */
object NovelWorkspaceZipExport {

    /** 复用 `NovelBookExport.EXPORT_DIR`（FileProvider 已登记 `share/`）。 */
    const val EXPORT_DIR = NovelBookExport.EXPORT_DIR

    private const val COPY_BUFFER_BYTES = 8192

    enum class Mode(val label: String) {
        PROSE("正文"),
        PROJECT("项目"),
    }

    data class Progress(
        val doneFiles: Int,
        val totalFiles: Int,
        val currentEntry: String,
    )

    data class ExportResult(
        val file: File,
        val fileCount: Int,
        val totalBytes: Long,
    )

    /** 导出文件名：`书名-正文-yyyyMMdd.zip` / `书名-项目-yyyyMMdd.zip`。 */
    fun fileName(bookTitle: String, mode: Mode, now: Date = Date()): String {
        val clean = WorkspaceNovelWriter.sanitizeTitle(bookTitle).ifBlank { "作品" }
        val day = SimpleDateFormat("yyyyMMdd", Locale.US).format(now)
        return "$clean-${mode.label}-$day.zip"
    }

    /** 仅导出正式正文目录。 */
    fun exportProseZip(
        projectDir: File,
        outputDir: File,
        bookTitle: String = projectDir.name,
        now: Date = Date(),
        isCancelled: () -> Boolean = { false },
        onProgress: (Progress) -> Unit = {},
    ): ExportResult {
        val textDir = WorkspaceNovelLibrary.textDirOf(projectDir)
            ?: throw IllegalStateException("找不到正式正文目录（正文/ 或 03_正文/）")
        if (!NovelFileSafety.isInside(projectDir, textDir) || isSymlink(textDir)) {
            throw SecurityException("正文目录异常，已中止导出")
        }
        return zipDirectory(
            sourceRoot = textDir,
            guardRoot = projectDir,
            outputDir = outputDir,
            targetName = fileName(bookTitle, Mode.PROSE, now),
            isCancelled = isCancelled,
            onProgress = onProgress,
        )
    }

    /** 导出当前作品完整项目目录（含正文、资料、设定、草稿、归档）。 */
    fun exportProjectZip(
        projectDir: File,
        outputDir: File,
        bookTitle: String = projectDir.name,
        now: Date = Date(),
        isCancelled: () -> Boolean = { false },
        onProgress: (Progress) -> Unit = {},
    ): ExportResult {
        if (!projectDir.isDirectory || isSymlink(projectDir)) {
            throw IllegalStateException("找不到当前作品目录")
        }
        return zipDirectory(
            sourceRoot = projectDir,
            guardRoot = projectDir,
            outputDir = outputDir,
            targetName = fileName(bookTitle, Mode.PROJECT, now),
            isCancelled = isCancelled,
            onProgress = onProgress,
        )
    }

    /** Android 入口：输出到 `cacheDir/share/novel-export/`，导出前清理上一次缓存。 */
    fun exportFromWorkspace(
        context: Context,
        repository: NovelRepository,
        workId: String,
        mode: Mode,
        isCancelled: () -> Boolean = { false },
        onProgress: (Progress) -> Unit = {},
    ): ExportResult {
        val projectDir = repository.workspaceProjectDir(workId)
            ?: throw IllegalStateException("找不到当前作品的工作区目录")
        val outputDir = File(context.cacheDir, EXPORT_DIR)
        if (NovelFileSafety.isInside(projectDir, outputDir)) {
            throw SecurityException("导出目录不能位于作品目录内部")
        }
        outputDir.listFiles()?.forEach { it.delete() }
        if (!outputDir.isDirectory && !outputDir.mkdirs()) {
            throw IllegalStateException("无法创建导出缓存目录")
        }
        val title = projectDir.name.ifBlank { workId }
        return when (mode) {
            Mode.PROSE -> exportProseZip(projectDir, outputDir, title, isCancelled = isCancelled, onProgress = onProgress)
            Mode.PROJECT -> exportProjectZip(projectDir, outputDir, title, isCancelled = isCancelled, onProgress = onProgress)
        }
    }

    /**
     * 核心只读打包逻辑：
     * - 校验 `outputDir` 不在 `guardRoot` / `sourceRoot` 内；
     * - 递归收集目录内所有真实普通文件（跳过软链接与越界路径）；
     * - 按相对路径排序，使用 UTF-8 写入标准 ZIP，逐块复制原始字节；
     * - 写到同目录 `.tmp` 文件，全部成功后原子换名，异常或取消时清理临时文件。
     */
    internal fun zipDirectory(
        sourceRoot: File,
        guardRoot: File,
        outputDir: File,
        targetName: String,
        isCancelled: () -> Boolean = { false },
        onProgress: (Progress) -> Unit = {},
    ): ExportResult {
        if (!sourceRoot.isDirectory) {
            throw IllegalStateException("源目录不存在：${sourceRoot.name}")
        }
        if (NovelFileSafety.isInside(guardRoot, outputDir) || NovelFileSafety.isInside(sourceRoot, outputDir)) {
            throw SecurityException("导出目录不能位于源作品目录内")
        }
        if (!outputDir.isDirectory && !outputDir.mkdirs() && !outputDir.isDirectory) {
            throw IOException("无法创建导出目录")
        }

        val entries = collectEntries(sourceRoot, guardRoot, isCancelled)
        if (entries.isEmpty()) {
            throw IllegalStateException("当前目录没有可导出的文件")
        }
        val fileCount = entries.count { it.first != null }

        val target = File(outputDir, targetName)
        val tmp = File(outputDir, ".$targetName.${System.nanoTime()}.tmp")
        var totalBytes = 0L
        val buffer = ByteArray(COPY_BUFFER_BYTES)

        try {
            ZipOutputStream(BufferedOutputStream(FileOutputStream(tmp)), Charsets.UTF_8).use { zos ->
                entries.forEachIndexed { idx, (file, relPath) ->
                    checkCancelled(isCancelled)
                    onProgress(Progress(idx, entries.size, relPath))
                    if (file == null) {
                        // 空目录条目：只保留结构，不写内容。
                        zos.putNextEntry(ZipEntry(relPath))
                        zos.closeEntry()
                    } else {
                        val entry = ZipEntry(relPath).apply {
                            time = file.lastModified()
                        }
                        zos.putNextEntry(entry)
                        FileInputStream(file).use { input ->
                            while (true) {
                                checkCancelled(isCancelled)
                                val read = input.read(buffer)
                                if (read < 0) break
                                zos.write(buffer, 0, read)
                                totalBytes += read
                            }
                        }
                        zos.closeEntry()
                    }
                    onProgress(Progress(idx + 1, entries.size, relPath))
                }
                zos.finish()
            }
            checkCancelled(isCancelled)
            moveReplace(tmp, target)
            return ExportResult(file = target, fileCount = fileCount, totalBytes = totalBytes)
        } catch (e: Throwable) {
            tmp.delete()
            if (e is CancellationException) throw e
            if (e is IOException) throw e
            throw IOException(e.message ?: e.toString(), e)
        }
    }

    /** 收集 (文件, 相对路径)；空目录以 (null, "相对路径/") 表示。隐藏项与软链接一律跳过。 */
    private fun collectEntries(
        sourceRoot: File,
        guardRoot: File,
        isCancelled: () -> Boolean,
    ): List<Pair<File?, String>> {
        val rootCanonical = sourceRoot.canonicalFile
        val out = mutableListOf<Pair<File?, String>>()

        fun visibleChildren(dir: File): List<File> =
            dir.listFiles()
                ?.filterNot { it.name.startsWith(".") }
                ?.filterNot { isSymlink(it) }
                ?.filter { NovelFileSafety.isInside(guardRoot, it) && NovelFileSafety.isInside(sourceRoot, it) }
                ?.sortedBy { it.name }
                .orEmpty()

        fun walk(dir: File) {
            checkCancelled(isCancelled)
            for (child in visibleChildren(dir)) {
                checkCancelled(isCancelled)
                when {
                    child.isDirectory -> {
                        if (visibleChildren(child).isEmpty()) {
                            val rel = child.canonicalFile.relativeTo(rootCanonical).invariantSeparatorsPath
                            if (rel.isNotEmpty() && !rel.startsWith("../")) {
                                out += null to "$rel/"
                            }
                        } else {
                            walk(child)
                        }
                    }
                    child.isFile -> {
                        val rel = child.canonicalFile.relativeTo(rootCanonical).invariantSeparatorsPath
                        if (rel.isNotEmpty() && !rel.startsWith("../")) {
                            out += child to rel
                        }
                    }
                }
            }
        }

        walk(sourceRoot)
        return out.sortedBy { it.second }
    }

    private fun checkCancelled(isCancelled: () -> Boolean) {
        if (isCancelled() || Thread.currentThread().isInterrupted) {
            throw CancellationException("已取消导出")
        }
    }

    private fun isSymlink(file: File): Boolean = runCatching {
        Files.isSymbolicLink(file.toPath())
    }.getOrDefault(false)

    private fun moveReplace(tmp: File, target: File) {
        try {
            Files.move(
                tmp.toPath(),
                target.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING,
            )
        } catch (_: Exception) {
            Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }
}
