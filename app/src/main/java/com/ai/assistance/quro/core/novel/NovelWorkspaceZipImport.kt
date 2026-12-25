package com.ai.assistance.quro.core.novel

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.CancellationException
import java.util.zip.ZipFile

/**
 * 小说项目 ZIP 安全导入（与 [NovelWorkspaceZipExport] 往返）：
 * - 先 [inspect] 出计划：逐条校验路径（Zip-Slip、绝对路径、盘符、`..` 一律拒绝整包），
 *   隐藏项（如 `.git`）与 `草稿分支区/` 条目跳过并列明，绝不导入伪造的草稿清单；
 * - 条目数、单文件与总解压大小有上限，防 zip 炸弹；
 * - 与现有正式文件冲突的条目在计划里列明；未获作者明确覆盖确认时 [importProjectZip] 拒绝执行，
 *   绝不静默覆盖正式稿；
 * - 解压先落项目内隐藏暂存目录并逐个校验 containment，全部成功后才逐个移入正式位置；
 *   移入中途失败按备份回滚已移入文件；暂存目录最终清理。
 * - ZIP 里的软链接条目只会作为普通文件落盘（不创建软链接），目标路径仍受 containment 约束。
 */
object NovelWorkspaceZipImport {

    const val MAX_ENTRIES = 10_000
    const val MAX_SINGLE_FILE_BYTES = 128L * 1024 * 1024
    const val MAX_TOTAL_BYTES = 512L * 1024 * 1024

    private const val STAGING_PREFIX = ".oao-import-staging-"
    private const val COPY_BUFFER_BYTES = 8192

    data class PlannedEntry(
        val relativePath: String,
        val isDirectory: Boolean,
        val sizeBytes: Long,
        /** 目标位置已有同名正式文件，导入将覆盖它。 */
        val conflictsWithExisting: Boolean,
    )

    data class ImportPlan(
        val entries: List<PlannedEntry>,
        /** 被跳过的条目（隐藏项、草稿分支区），原样列明给作者看。 */
        val skipped: List<String>,
        val totalBytes: Long,
        /** inspect 时判定的包装层前缀，解压时原样沿用，避免两次判定不一致。 */
        val stripPrefix: String? = null,
    ) {
        val conflicts: List<PlannedEntry> get() = entries.filter { it.conflictsWithExisting }
        val fileCount: Int get() = entries.count { !it.isDirectory }
    }

    data class ImportResult(
        val importedFiles: Int,
        val overwrittenFiles: Int,
        val skipped: List<String>,
        val totalBytes: Long,
    )

    /** 冲突未获覆盖确认时抛出，携带冲突清单供界面展示。 */
    class ImportConflictException(val conflicts: List<String>) :
        IOException("导入将覆盖 ${conflicts.size} 份现有文件，需作者确认：${conflicts.take(5).joinToString("、")}")

    /**
     * 校验 ZIP 并生成导入计划，不写任何文件。
     * 路径非法、超限、重复条目直接抛错拒绝整包；隐藏与草稿分支区条目记入 skipped。
     */
    fun inspect(zipFile: File, projectDir: File): ImportPlan {
        if (!zipFile.isFile) throw IOException("找不到要导入的 ZIP 文件")
        if (!projectDir.isDirectory) throw IOException("找不到当前作品目录")
        ZipFile(zipFile, Charsets.UTF_8).use { zip ->
            val rawEntries = zip.entries().toList()
            if (rawEntries.size > MAX_ENTRIES) {
                throw SecurityException("ZIP 条目过多（${rawEntries.size} > $MAX_ENTRIES），拒绝导入")
            }
            val normalized = rawEntries.map { entry ->
                val name = entry.name.replace('\\', '/')
                validateEntryName(name)
                name to entry
            }
            val stripPrefix = commonWrapperPrefix(normalized.map { it.first }, projectDir)
            val planned = mutableListOf<PlannedEntry>()
            val skipped = mutableListOf<String>()
            val seen = mutableSetOf<String>()
            var total = 0L
            for ((rawName, entry) in normalized) {
                val rel = if (stripPrefix != null) rawName.removePrefix(stripPrefix) else rawName
                if (rel.isEmpty()) continue
                val isDir = entry.isDirectory || rel.endsWith("/")
                val cleanRel = rel.trimEnd('/')
                if (cleanRel.isEmpty()) continue
                val segments = cleanRel.split('/')
                if (segments.any { it.startsWith(".") } || segments.first() == NovelDraftBranchStore.DRAFT_BRANCH_DIR) {
                    skipped.add(rawName)
                    continue
                }
                if (!seen.add(cleanRel)) {
                    throw SecurityException("ZIP 存在重复条目：$cleanRel，拒绝导入")
                }
                val size = if (isDir) 0L else entry.size
                if (size < 0) throw SecurityException("ZIP 条目大小异常：$cleanRel，拒绝导入")
                if (size > MAX_SINGLE_FILE_BYTES) {
                    throw SecurityException("ZIP 单文件过大：$cleanRel（$size 字节），拒绝导入")
                }
                total += size
                if (total > MAX_TOTAL_BYTES) {
                    throw SecurityException("ZIP 解压总大小超限（> $MAX_TOTAL_BYTES 字节），拒绝导入")
                }
                val target = File(projectDir, cleanRel)
                if (!NovelFileSafety.isInside(projectDir, target)) {
                    throw SecurityException("ZIP 条目路径越界：$cleanRel，拒绝导入")
                }
                planned.add(
                    PlannedEntry(
                        relativePath = cleanRel,
                        isDirectory = isDir,
                        sizeBytes = size,
                        conflictsWithExisting = !isDir && target.isFile,
                    ),
                )
            }
            if (planned.none { !it.isDirectory }) {
                throw IOException("ZIP 里没有可导入的文件")
            }
            return ImportPlan(
                entries = planned,
                skipped = skipped,
                totalBytes = total,
                stripPrefix = stripPrefix,
            )
        }
    }

    /**
     * 执行导入。[overwriteConfirmed] 为作者在界面上看过冲突清单后的明确确认；
     * 有冲突且未确认时抛 [ImportConflictException]，零文件改动。
     */
    fun importProjectZip(
        zipFile: File,
        projectDir: File,
        overwriteConfirmed: Boolean,
        isCancelled: () -> Boolean = { false },
        onProgress: (done: Int, total: Int, current: String) -> Unit = { _, _, _ -> },
    ): ImportResult {
        val plan = inspect(zipFile, projectDir)
        if (plan.conflicts.isNotEmpty() && !overwriteConfirmed) {
            throw ImportConflictException(plan.conflicts.map { it.relativePath })
        }
        val staging = File(projectDir, STAGING_PREFIX + System.nanoTime())
        val backupDir = File(staging, ".backup")
        val extractDir = File(staging, "extract")
        val moved = mutableListOf<Pair<File, File?>>() // 正式目标 to 备份（null = 原本不存在）
        try {
            if (!extractDir.mkdirs() && !extractDir.isDirectory) {
                throw IOException("无法创建导入暂存目录")
            }
            extractPlanned(zipFile, plan, extractDir, isCancelled, onProgress)
            // 全部解压校验成功后才移入正式位置；覆盖前先备份，失败逐个回滚。
            for (entry in plan.entries) {
                checkCancelled(isCancelled)
                val target = File(projectDir, entry.relativePath)
                if (!NovelFileSafety.isInside(projectDir, target)) {
                    throw SecurityException("导入目标路径越界：${entry.relativePath}")
                }
                if (entry.isDirectory) {
                    if (!target.isDirectory && !target.mkdirs() && !target.isDirectory) {
                        throw IOException("无法创建目录：${entry.relativePath}")
                    }
                    continue
                }
                val staged = File(extractDir, entry.relativePath)
                var backup: File? = null
                if (target.isFile) {
                    backup = File(backupDir, entry.relativePath)
                    backup.parentFile?.mkdirs()
                    Files.copy(target.toPath(), backup.toPath(), StandardCopyOption.REPLACE_EXISTING)
                }
                target.parentFile?.mkdirs()
                moveReplace(staged, target)
                moved.add(target to backup)
            }
            return ImportResult(
                importedFiles = plan.fileCount,
                overwrittenFiles = plan.conflicts.size,
                skipped = plan.skipped,
                totalBytes = plan.totalBytes,
            )
        } catch (e: Throwable) {
            // 回滚已移入文件：有备份的恢复备份，原本不存在的删除。
            for ((target, backup) in moved.asReversed()) {
                runCatching {
                    if (backup != null && backup.isFile) {
                        moveReplace(backup, target)
                    } else {
                        target.delete()
                    }
                }
            }
            if (e is CancellationException || e is IOException) throw e
            throw IOException(e.message ?: e.toString(), e)
        } finally {
            staging.deleteRecursively()
        }
    }

    private fun extractPlanned(
        zipFile: File,
        plan: ImportPlan,
        extractDir: File,
        isCancelled: () -> Boolean,
        onProgress: (Int, Int, String) -> Unit,
    ) {
        val plannedByPath = plan.entries.associateBy { it.relativePath }
        ZipFile(zipFile, Charsets.UTF_8).use { zip ->
            val rawEntries = zip.entries().toList()
            val stripPrefix = plan.stripPrefix
            var done = 0
            val buffer = ByteArray(COPY_BUFFER_BYTES)
            for (entry in rawEntries) {
                checkCancelled(isCancelled)
                val rawName = entry.name.replace('\\', '/')
                val rel = (if (stripPrefix != null) rawName.removePrefix(stripPrefix) else rawName).trimEnd('/')
                val planned = plannedByPath[rel] ?: continue
                if (planned.isDirectory) {
                    File(extractDir, rel).mkdirs()
                    continue
                }
                val dest = File(extractDir, rel)
                if (!NovelFileSafety.isInside(extractDir, dest)) {
                    throw SecurityException("ZIP 条目路径越界：$rel，拒绝导入")
                }
                dest.parentFile?.mkdirs()
                var written = 0L
                zip.getInputStream(entry).use { input ->
                    FileOutputStream(dest).use { out ->
                        while (true) {
                            checkCancelled(isCancelled)
                            val read = input.read(buffer)
                            if (read < 0) break
                            written += read
                            if (written > MAX_SINGLE_FILE_BYTES) {
                                throw SecurityException("ZIP 单文件解压超限：$rel，拒绝导入")
                            }
                            out.write(buffer, 0, read)
                        }
                    }
                }
                if (entry.size >= 0 && written != entry.size) {
                    throw IOException("ZIP 条目大小不一致：$rel")
                }
                done++
                onProgress(done, plan.fileCount, rel)
            }
        }
    }

    private fun validateEntryName(name: String) {
        if (name.isEmpty()) throw SecurityException("ZIP 存在空名条目，拒绝导入")
        if (name.startsWith("/") || name.startsWith("\\")) {
            throw SecurityException("ZIP 存在绝对路径条目：$name，拒绝导入")
        }
        if (name.length >= 2 && name[1] == ':' && name[0].isLetter()) {
            throw SecurityException("ZIP 存在盘符路径条目：$name，拒绝导入")
        }
        val segments = name.trimEnd('/').split('/')
        if (segments.any { it.isEmpty() || it == "." || it == ".." }) {
            throw SecurityException("ZIP 条目路径非法：$name，拒绝导入")
        }
        if (name.any { it.code < 0x20 }) {
            throw SecurityException("ZIP 条目名含控制字符，拒绝导入")
        }
    }

    /**
     * 若全部条目都包在同一个顶层目录里（且根下没有文件），返回该目录前缀以便剥掉；
     * 本软件导出的项目 ZIP 无包装层，返回 null。
     *
     * 但顶层目录若已是项目里现有的目录（如「正文」），它就不是包装层而是
     * 目标板块本身：剥掉会把「正文/第1章.txt」落到项目根、绕过与正式稿的
     * 冲突确认。此时不剥，条目按原路径导入并照常走冲突判定。
     */
    private fun commonWrapperPrefix(names: List<String>, projectDir: File): String? {
        val cleaned = names.filter { it.isNotEmpty() }
        if (cleaned.isEmpty()) return null
        if (cleaned.any { !it.trimEnd('/').contains('/') }) return null
        val first = cleaned.first().substringBefore('/')
        if (first.isEmpty() || first.startsWith(".")) return null
        if (File(projectDir, first).exists()) return null
        return if (cleaned.all { it.startsWith("$first/") }) "$first/" else null
    }

    private fun checkCancelled(isCancelled: () -> Boolean) {
        if (isCancelled() || Thread.currentThread().isInterrupted) {
            throw CancellationException("已取消导入")
        }
    }

    private fun moveReplace(source: File, target: File) {
        try {
            Files.move(
                source.toPath(),
                target.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING,
            )
        } catch (_: Exception) {
            Files.move(source.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }
}
