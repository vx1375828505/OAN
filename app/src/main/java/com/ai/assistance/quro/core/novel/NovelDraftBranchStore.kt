package com.ai.assistance.quro.core.novel

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 绑定作品工作区的「草稿分支区」后端存储与合并控制。
 *
 * 设计红线：
 * 1. 与历史备份目录 `草稿/`（旧库 `05_草稿/`）完全隔离，独立放在作品根目录的 `草稿分支区/` 下，
 *    不在正文目录生成任何临时副本。
 * 2. AI 新建或修改任何作品文件（正文、细纲、设定、规则、总纲等一视同仁）只落到该任务/分支的草稿区，
 *    正式文件在用户在软件内明确确认合入之前保持只读、不被覆盖/移动/替换。
 * 3. 同一任务首次修改已有文件时复制底稿并记录 SHA-256 基线；后续多轮修改沿用同一份草稿，
 *    绝不每轮重新以正式稿覆盖草稿，也不改写基线。
 * 4. 批量合入前对所有选定文件做严格预检（草稿存在、有效 UTF-8、非空白、路径安全、
 *    新增目标不存在、已有文件基线未漂移）。任一项失败即中止整批，零正式文件被改动。
 * 5. 合入前先完整备份所有待覆盖的正式文件；若中途任一写回失败，立即回滚本批已写文件，
 *    不留下半写状态，同时保留草稿供排查与重审。
 * 6. 已合入的批次支持按批次退回；若正式文件在合入后又被别处改动，默认中止退回防止静默覆盖。
 */
object NovelDraftBranchStore {

    const val DRAFT_BRANCH_DIR = "草稿分支区"

    private const val BRANCHES_SUBDIR = "branches"
    private const val MERGED_SUBDIR = "merged"
    private const val FILES_SUBDIR = "files"
    private const val BASELINES_SUBDIR = "baselines"
    private const val BACKUPS_SUBDIR = "backups"
    private const val ROLLED_BACK_SUBDIR = "rolled_back"
    private const val MANIFEST_FILE = "manifest.json"
    private const val RECORD_FILE = "record.json"
    private const val JOURNAL_FILE = "journal.json"

    // 合入 journal 阶段：写正式文件前落 PREPARED，全部完成才 COMMITTED；
    // 进程在中间被杀，下次访问时按 journal 回滚或确认完成，绝不留无记录的半合入。
    private const val JOURNAL_PREPARED = "PREPARED"
    private const val JOURNAL_APPLIED = "APPLIED"
    private const val JOURNAL_RECORDED = "RECORDED"
    private const val JOURNAL_COMMITTED = "COMMITTED"
    private const val JOURNAL_ROLLED_BACK = "ROLLED_BACK"

    private val SAFE_ID = Regex("""[^A-Za-z0-9._-]""")

    enum class ReviewStatus {
        PENDING,
        APPROVED,
        REJECTED,
        MERGED,
    }

    enum class DiffKind {
        UNCHANGED,
        ADDED,
        REMOVED,
    }

    data class DiffLine(
        val kind: DiffKind,
        val text: String,
    )

    data class FileDiff(
        val relativePath: String,
        val isNew: Boolean,
        val baselineText: String,
        val draftText: String,
        val lines: List<DiffLine>,
    )

    data class DraftEntry(
        val relativePath: String,
        val isNew: Boolean,
        val baselineSha256: String?,
        val status: ReviewStatus,
        val source: String,
        val revision: Int,
        val createdAt: Long,
        val updatedAt: Long,
        val mergeId: String? = null,
        /** 暂存/批准时草稿内容的 SHA-256；合入时与当前草稿比对，变了就拒绝合入。旧清单可为 null。 */
        val draftSha256: String? = null,
    )

    /** 作者确认合入时绑定的草稿版本：合入的必须是作者看过的那一版。 */
    data class MergeSelection(
        val relativePath: String,
        val revision: Int,
        val draftSha256: String?,
    )

    /** 一次未完成合入的恢复结果（进程被杀后下次访问时产生）。 */
    data class MergeRecovery(
        val mergeId: String,
        val ok: Boolean,
        val message: String,
    )

    data class DraftBranch(
        val branchId: String,
        val entries: List<DraftEntry>,
        /** manifest.json 损坏时的错误说明；非 null 时 entries 不可信，界面必须显式报错。 */
        val manifestError: String? = null,
    )

    data class StageResult(
        val ok: Boolean,
        val branchId: String,
        val relativePath: String,
        val isNew: Boolean,
        val revision: Int,
        val draftFile: File? = null,
        val message: String,
        val draftSha256: String? = null,
    )

    data class PreflightIssue(
        val relativePath: String,
        val reason: String,
    )

    data class MergeResult(
        val ok: Boolean,
        val mergeId: String? = null,
        val mergedPaths: List<String> = emptyList(),
        val issues: List<PreflightIssue> = emptyList(),
        val message: String,
    )

    data class MergeRecordItem(
        val relativePath: String,
        val isNew: Boolean,
        val baselineSha256: String?,
        val mergedSha256: String,
    )

    data class MergeRecord(
        val mergeId: String,
        val branchId: String,
        val mergedAt: Long,
        val rolledBack: Boolean,
        val rolledBackAt: Long? = null,
        val items: List<MergeRecordItem>,
    )

    data class RollbackResult(
        val ok: Boolean,
        val mergeId: String,
        val restoredPaths: List<String> = emptyList(),
        val issues: List<PreflightIssue> = emptyList(),
        val message: String,
    )

    /** 某部作品的草稿分支区根目录（与 `05_草稿/`、`草稿/` 历史备份隔离）。 */
    fun draftBranchRoot(projectDir: File): File = File(projectDir, DRAFT_BRANCH_DIR)

    /**
     * 为已有作品补建缺失的 `草稿分支区/` 目录。
     * 不重铺模板、不覆盖或迁移任何现有文件与历史备份。
     */
    fun ensureDraftBranchDir(projectDir: File): File {
        val root = draftBranchRoot(projectDir)
        if (!root.isDirectory) {
            root.mkdirs()
        }
        return root
    }

    /** 判断 [file] 是否落在 [projectDir] 的 `草稿分支区/` 内部（含目录本身）。 */
    fun isInsideDraftBranchArea(projectDir: File, file: File): Boolean =
        NovelFileSafety.isInside(draftBranchRoot(projectDir), file)

    /**
     * 向上查找 [file] 所属的绑定小说作品目录（含 `正文/` 或 `03_正文/`）。
     * 若不在任何作品工作区内，返回 null。
     */
    fun findBoundProjectDir(file: File): File? {
        var cur: File? = runCatching { file.canonicalFile }.getOrDefault(file.absoluteFile)
        while (cur != null) {
            if (cur.isDirectory && WorkspaceNovelLibrary.isProjectDir(cur)) {
                return cur
            }
            cur = cur.parentFile
        }
        return null
    }

    /**
     * 计算 [target] 相对 [projectDir] 的安全路径（`/` 分隔）。
     * 越界、指向根目录本身、或落在 `草稿分支区/` 内部一律返回 null。
     */
    fun relativePathInside(projectDir: File, target: File): String? {
        if (!NovelFileSafety.isInside(projectDir, target)) return null
        if (isInsideDraftBranchArea(projectDir, target)) return null
        return runCatching {
            val root = projectDir.canonicalFile
            val f = target.canonicalFile
            if (f == root) return@runCatching null
            f.relativeTo(root).invariantSeparatorsPath
        }.getOrNull()?.takeIf { isValidRelativePath(it) }
    }

    /** 归一化分支 ID（通常传 sessionId），保证可安全作为目录名。 */
    fun sanitizeBranchId(raw: String): String {
        val cleaned = raw.trim().replace(SAFE_ID, "_").trim('_', '.')
        return cleaned.ifEmpty { "default" }.take(80)
    }

    /** 校验相对路径：非空、非绝对路径、不含 `..`、不落在 `草稿分支区/` 下。 */
    fun isValidRelativePath(relativePath: String): Boolean {
        val norm = relativePath.replace('\\', '/').trim()
        if (norm.isEmpty() || norm.startsWith('/')) return false
        val parts = norm.split('/')
        if (parts.any { it.isEmpty() || it == "." || it == ".." }) return false
        if (parts.first() == DRAFT_BRANCH_DIR) return false
        return true
    }

    /**
     * 把 AI 生成或修改的内容暂存到指定草稿分支中。
     * - 首次修改已有文件：记录正式文件 SHA-256 基线并复制一份底稿到 `baselines/`。
     * - 首次新建文件：标记 `isNew = true`、`baselineSha256 = null`。
     * - 同一分支后续修改同一文件：保留原基线与底稿不动，只更新 `files/` 中的草稿并递增版本号。
     * - 全过程绝不修改正式文件。
     */
    fun stageFile(
        projectDir: File,
        branchId: String,
        relativePath: String,
        newContent: String,
        source: String,
        nowMs: Long = System.currentTimeMillis(),
    ): StageResult {
        val safeBranch = sanitizeBranchId(branchId)
        val normPath = relativePath.replace('\\', '/').trim()
        if (!isValidRelativePath(normPath)) {
            return StageResult(
                ok = false,
                branchId = safeBranch,
                relativePath = normPath,
                isNew = false,
                revision = 0,
                message = "非法路径，拒绝暂存：$relativePath",
            )
        }
        val formalFile = resolveFormalFile(projectDir, normPath)
            ?: return StageResult(
                ok = false,
                branchId = safeBranch,
                relativePath = normPath,
                isNew = false,
                revision = 0,
                message = "目标路径越界或位于草稿分支区内，拒绝暂存：$normPath",
            )
        // UTF-8 有效性校验
        try {
            newContent.toByteArray(Charsets.UTF_8)
        } catch (e: Exception) {
            return StageResult(
                ok = false,
                branchId = safeBranch,
                relativePath = normPath,
                isNew = false,
                revision = 0,
                message = "内容无法按 UTF-8 编码，未暂存：${e.message}",
            )
        }

        val branchDir = branchDir(projectDir, safeBranch)
        runCatching { recoverIncompleteMerges(projectDir) }
        val manifestLoad = loadManifest(branchDir)
        if (manifestLoad.error != null) {
            return StageResult(
                ok = false,
                branchId = safeBranch,
                relativePath = normPath,
                isNew = false,
                revision = 0,
                message = "草稿清单已损坏，拒绝暂存以免覆盖原清单：${manifestLoad.error}（正式文件与原清单均未改动）",
            )
        }
        val existingEntries = manifestLoad.entries.toMutableList()
        val existingIdx = existingEntries.indexOfFirst { it.relativePath == normPath }
        val draftFile = File(File(branchDir, FILES_SUBDIR), normPath)

        return try {
            ensureDraftBranchDir(projectDir)
            val entry: DraftEntry
            if (existingIdx < 0) {
                val isNew = !formalFile.exists()
                val baselineSha = if (isNew) {
                    null
                } else {
                    if (!formalFile.isFile) {
                        return StageResult(
                            ok = false,
                            branchId = safeBranch,
                            relativePath = normPath,
                            isNew = false,
                            revision = 0,
                            message = "目标不是普通文件，无法创建草稿基线：$normPath",
                        )
                    }
                    val formalText = readUtf8Strict(formalFile)
                    val baselineFile = File(File(branchDir, BASELINES_SUBDIR), normPath)
                    NovelFileSafety.replaceText(baselineFile, formalText)
                    sha256Hex(formalText)
                }
                entry = DraftEntry(
                    relativePath = normPath,
                    isNew = isNew,
                    baselineSha256 = baselineSha,
                    status = ReviewStatus.PENDING,
                    source = source,
                    revision = 1,
                    createdAt = nowMs,
                    updatedAt = nowMs,
                    draftSha256 = sha256Hex(newContent),
                )
                existingEntries.add(entry)
            } else {
                val prev = existingEntries[existingIdx]
                entry = prev.copy(
                    status = ReviewStatus.PENDING,
                    source = source,
                    revision = prev.revision + 1,
                    updatedAt = nowMs,
                    mergeId = null,
                    draftSha256 = sha256Hex(newContent),
                )
                existingEntries[existingIdx] = entry
            }
            // 先落清单（新版本 + PENDING + 内容哈希）再换草稿内容：
            // 若换内容失败，清单已是待审新版且哈希与旧内容不符，合入会被绑定校验拒绝；
            // 绝不出现「新内容挂在旧 APPROVED 状态下」的窗口。
            saveManifestEntries(branchDir, existingEntries)
            NovelFileSafety.replaceText(draftFile, newContent)
            val actionLabel = if (entry.isNew) "新增草稿" else "修改草稿"
            StageResult(
                ok = true,
                branchId = safeBranch,
                relativePath = normPath,
                isNew = entry.isNew,
                revision = entry.revision,
                draftFile = draftFile,
                message = "已暂存到$DRAFT_BRANCH_DIR/$safeBranch/$normPath（$actionLabel，第 ${entry.revision} 版）；正式文件未改动，请在软件内审核后确认合入。",
                draftSha256 = entry.draftSha256,
            )
        } catch (e: Exception) {
            StageResult(
                ok = false,
                branchId = safeBranch,
                relativePath = normPath,
                isNew = false,
                revision = 0,
                message = "暂存草稿失败：${e.message}（正式文件未改动）",
            )
        }
    }

    /** 读取某分支中某相对路径当前的草稿文本（不存在返回 null）。 */
    fun readDraftText(projectDir: File, branchId: String, relativePath: String): String? {
        val normPath = relativePath.replace('\\', '/').trim()
        if (!isValidRelativePath(normPath)) return null
        val safeBranch = sanitizeBranchId(branchId)
        val f = File(File(branchDir(projectDir, safeBranch), FILES_SUBDIR), normPath)
        if (!f.isFile || !NovelFileSafety.isInside(branchDir(projectDir, safeBranch), f)) return null
        return runCatching { readUtf8Strict(f) }.getOrNull()
    }

    /** 列出项目下所有草稿分支及其待审/已审条目。访问前先恢复未完成的合入。 */
    fun listBranches(projectDir: File): List<DraftBranch> {
        runCatching { recoverIncompleteMerges(projectDir) }
        val branchesRoot = File(draftBranchRoot(projectDir), BRANCHES_SUBDIR)
        if (!branchesRoot.isDirectory) return emptyList()
        return branchesRoot.listFiles()
            ?.filter { it.isDirectory }
            ?.sortedBy { it.name }
            ?.map { dir ->
                val load = loadManifest(dir)
                DraftBranch(branchId = dir.name, entries = load.entries, manifestError = load.error)
            }
            .orEmpty()
    }

    /** 获取单个草稿分支的清单。 */
    fun getBranch(projectDir: File, branchId: String): DraftBranch? {
        runCatching { recoverIncompleteMerges(projectDir) }
        val safeBranch = sanitizeBranchId(branchId)
        val dir = branchDir(projectDir, safeBranch)
        if (!dir.isDirectory) return null
        val load = loadManifest(dir)
        return DraftBranch(branchId = safeBranch, entries = load.entries, manifestError = load.error)
    }

    /** 当前草稿内容的 SHA-256（不存在或不可读返回 null），供确认合入时绑定版本。 */
    fun draftContentSha256(projectDir: File, branchId: String, relativePath: String): String? =
        readDraftText(projectDir, branchId, relativePath)?.let { sha256Hex(it) }

    /** 等待作者动作的条目数：待审 + 已通过未合入；已拒绝/已合入不算待审。 */
    fun awaitingAuthorCount(entries: List<DraftEntry>): Int =
        entries.count { it.status == ReviewStatus.PENDING || it.status == ReviewStatus.APPROVED }

    /** 计算某个草稿条目相对于基线的逐行差异（供软件内逐文件审核展示）。 */
    fun diffFor(projectDir: File, branchId: String, relativePath: String): FileDiff? {
        val safeBranch = sanitizeBranchId(branchId)
        val normPath = relativePath.replace('\\', '/').trim()
        if (!isValidRelativePath(normPath)) return null
        val dir = branchDir(projectDir, safeBranch)
        val entry = loadManifest(dir).entries.firstOrNull { it.relativePath == normPath } ?: return null
        val draftFile = File(File(dir, FILES_SUBDIR), normPath)
        if (!draftFile.isFile) return null
        val draftText = runCatching { readUtf8Strict(draftFile) }.getOrNull() ?: return null
        val baselineText = if (entry.isNew) {
            ""
        } else {
            val baselineFile = File(File(dir, BASELINES_SUBDIR), normPath)
            runCatching { readUtf8Strict(baselineFile) }.getOrNull() ?: ""
        }
        return FileDiff(
            relativePath = normPath,
            isNew = entry.isNew,
            baselineText = baselineText,
            draftText = draftText,
            lines = computeLineDiff(baselineText, draftText),
        )
    }

    /** 更新某个待审文件的审核结论（通过 / 拒绝 / 待审）。不修改正式文件。 */
    fun setReviewStatus(
        projectDir: File,
        branchId: String,
        relativePath: String,
        status: ReviewStatus,
        nowMs: Long = System.currentTimeMillis(),
    ): Boolean {
        if (status == ReviewStatus.MERGED) return false
        val safeBranch = sanitizeBranchId(branchId)
        val normPath = relativePath.replace('\\', '/').trim()
        val dir = branchDir(projectDir, safeBranch)
        val load = loadManifest(dir)
        if (load.error != null) return false
        val entries = load.entries.toMutableList()
        val idx = entries.indexOfFirst { it.relativePath == normPath }
        if (idx < 0) return false
        if (entries[idx].status == ReviewStatus.MERGED) return false
        // 批准即绑定当前草稿内容哈希：批准后草稿再变，合入会被拒绝、必须重新审核。
        val boundSha = if (status == ReviewStatus.APPROVED) {
            draftContentSha256(projectDir, safeBranch, normPath) ?: return false
        } else {
            entries[idx].draftSha256
        }
        entries[idx] = entries[idx].copy(status = status, updatedAt = nowMs, draftSha256 = boundSha)
        return runCatching {
            saveManifestEntries(dir, entries)
            true
        }.getOrDefault(false)
    }

    /**
     * 一次性确认合入已审核通过的文件。
     * - 只合入 `status == APPROVED` 的文件；[selectedPaths] 非空时再限定在勾选集合内。
     *   待审文件必须先经作者批准（界面勾选确认时先批准并绑定哈希），不静默合入。
     * - [expectedSelections] 绑定作者确认时看到的版本与内容哈希；草稿此后被改动
     *   （版本或哈希不符）即预检拒绝，要求重新审核，绝不合入未看过的内容。
     * - 先完成全部文件的预检；任一项失败则立即中止，零正式文件改动，保留全部草稿。
     * - 再备份并落合入 journal；之后逐一原子写回。进程中途被杀，下次访问按 journal 恢复。
     */
    fun mergeApproved(
        projectDir: File,
        branchId: String,
        selectedPaths: Set<String>? = null,
        nowMs: Long = System.currentTimeMillis(),
        expectedSelections: List<MergeSelection>? = null,
    ): MergeResult = mergeApprovedWithHooks(
        projectDir = projectDir,
        branchId = branchId,
        selectedPaths = selectedPaths,
        nowMs = nowMs,
        expectedSelections = expectedSelections,
    )

    internal fun mergeApprovedWithHooks(
        projectDir: File,
        branchId: String,
        selectedPaths: Set<String>? = null,
        nowMs: Long = System.currentTimeMillis(),
        expectedSelections: List<MergeSelection>? = null,
        saveRecord: (File, MergeRecord) -> Unit = ::saveMergeRecord,
        saveManifest: (File, List<DraftEntry>) -> Unit = ::saveManifestEntries,
    ): MergeResult {
        val safeBranch = sanitizeBranchId(branchId)
        runCatching { recoverIncompleteMerges(projectDir) }
        val dir = branchDir(projectDir, safeBranch)
        val manifestLoad = loadManifest(dir)
        if (manifestLoad.error != null) {
            return MergeResult(
                ok = false,
                issues = listOf(PreflightIssue(MANIFEST_FILE, manifestLoad.error)),
                message = "草稿清单已损坏，已中止合入，正式文件与原清单均未改动：${manifestLoad.error}",
            )
        }
        val entries = manifestLoad.entries.toMutableList()
        if (entries.isEmpty()) {
            return MergeResult(ok = false, message = "该草稿分支没有待审文件")
        }

        val normalizedSelected = selectedPaths?.map { it.replace('\\', '/').trim() }?.toSet()
        val targets = entries.filter { entry ->
            entry.status == ReviewStatus.APPROVED &&
                (normalizedSelected == null || entry.relativePath in normalizedSelected)
        }
        val expectedByPath = expectedSelections
            ?.associateBy { it.relativePath.replace('\\', '/').trim() }
            .orEmpty()
        if (targets.isEmpty()) {
            return MergeResult(ok = false, message = "没有已勾选或审核通过的待合入文件")
        }

        // ── 第 1 步：全量预检（不改任何正式文件） ──
        val issues = mutableListOf<PreflightIssue>()
        val prepared = mutableListOf<PreparedMerge>()
        for (entry in targets) {
            val draftFile = File(File(dir, FILES_SUBDIR), entry.relativePath)
            if (!draftFile.isFile || !NovelFileSafety.isInside(dir, draftFile)) {
                issues.add(PreflightIssue(entry.relativePath, "草稿文件缺失或路径异常"))
                continue
            }
            val draftText = try {
                readUtf8Strict(draftFile)
            } catch (e: Exception) {
                issues.add(PreflightIssue(entry.relativePath, "草稿 UTF-8 编码校验失败：${e.message}"))
                continue
            }
            if (draftText.isBlank()) {
                issues.add(PreflightIssue(entry.relativePath, "草稿内容为空或仅含空白，拒绝合入"))
                continue
            }
            val currentDraftSha = sha256Hex(draftText)
            val expected = expectedByPath[entry.relativePath]
            if (expected != null && expected.revision != entry.revision) {
                issues.add(PreflightIssue(entry.relativePath, "草稿已更新到第 ${entry.revision} 版，与作者确认的第 ${expected.revision} 版不一致，请重新审核"))
                continue
            }
            if (expected?.draftSha256 != null && expected.draftSha256 != currentDraftSha) {
                issues.add(PreflightIssue(entry.relativePath, "草稿内容在作者确认后已被改动，请重新审核"))
                continue
            }
            if (entry.draftSha256 != null && entry.draftSha256 != currentDraftSha) {
                issues.add(PreflightIssue(entry.relativePath, "草稿内容与批准时绑定的版本不一致，请重新审核"))
                continue
            }
            val formalFile = resolveFormalFile(projectDir, entry.relativePath)
            if (formalFile == null) {
                issues.add(PreflightIssue(entry.relativePath, "目标正式文件路径越界或非法"))
                continue
            }
            if (entry.isNew) {
                if (formalFile.exists()) {
                    issues.add(PreflightIssue(entry.relativePath, "拟新增的目标正式文件已存在，拒绝静默覆盖"))
                    continue
                }
                prepared.add(PreparedMerge(entry, formalFile, draftText, originalText = null))
            } else {
                if (!formalFile.isFile) {
                    issues.add(PreflightIssue(entry.relativePath, "原正式文件已不存在或已被移动，请重新审核"))
                    continue
                }
                val currentFormalText = try {
                    readUtf8Strict(formalFile)
                } catch (e: Exception) {
                    issues.add(PreflightIssue(entry.relativePath, "正式文件读取或 UTF-8 校验失败：${e.message}"))
                    continue
                }
                val currentSha = sha256Hex(currentFormalText)
                if (currentSha != entry.baselineSha256) {
                    issues.add(PreflightIssue(entry.relativePath, "正式文件在创建草稿后已被其他改动更新（基线冲突），请重新审核"))
                    continue
                }
                prepared.add(PreparedMerge(entry, formalFile, draftText, originalText = currentFormalText))
            }
        }
        if (issues.isNotEmpty()) {
            return MergeResult(
                ok = false,
                issues = issues,
                message = "合入预检未通过（共 ${issues.size} 项冲突或校验失败），已中止本次批量合入，正式文件与草稿均未改动。",
            )
        }

        // ── 第 2 步：备份全部将被覆盖的正式文件 ──
        val mergeId = newMergeId(safeBranch, nowMs)
        val mergeDir = File(File(draftBranchRoot(projectDir), MERGED_SUBDIR), mergeId)
        val backupsDir = File(mergeDir, BACKUPS_SUBDIR)
        try {
            mergeDir.mkdirs()
            for (item in prepared) {
                if (!item.entry.isNew && item.originalText != null) {
                    val backupFile = File(backupsDir, item.entry.relativePath)
                    NovelFileSafety.replaceText(backupFile, item.originalText)
                }
            }
        } catch (e: Exception) {
            return MergeResult(
                ok = false,
                issues = listOf(PreflightIssue("*", "备份正式文件失败：${e.message}")),
                message = "合入前备份失败，已中止批量合入，正式文件与草稿均未改动。",
            )
        }

        // ── 第 2.5 步：落合入 journal（写正式文件之前）。此后进程被杀，
        // 下次访问按 journal + 备份恢复，正式文件与回执不会不一致。 ──
        val recordItems = prepared.map { item ->
            MergeRecordItem(
                relativePath = item.entry.relativePath,
                isNew = item.entry.isNew,
                baselineSha256 = item.entry.baselineSha256,
                mergedSha256 = sha256Hex(item.draftText),
            )
        }
        val record = MergeRecord(
            mergeId = mergeId,
            branchId = safeBranch,
            mergedAt = nowMs,
            rolledBack = false,
            items = recordItems,
        )
        try {
            saveMergeJournal(mergeDir, record, JOURNAL_PREPARED)
        } catch (e: Exception) {
            return MergeResult(
                ok = false,
                issues = listOf(PreflightIssue(JOURNAL_FILE, "保存合入 journal 失败：${e.message}")),
                message = "合入前保存恢复日志失败，已中止批量合入，正式文件与草稿均未改动。",
            )
        }

        // ── 第 3 步：逐个原子写回正式文件；若中途失败则回滚本批已写文件 ──
        val applied = mutableListOf<PreparedMerge>()
        try {
            for (item in prepared) {
                NovelFileSafety.replaceText(item.formalFile, item.draftText)
                applied.add(item)
            }
        } catch (e: Exception) {
            val rollbackErrors = rollbackAppliedFiles(applied)
            if (rollbackErrors.isEmpty()) {
                runCatching { saveMergeJournal(mergeDir, record, JOURNAL_ROLLED_BACK) }
            }
            val msg = if (rollbackErrors.isEmpty()) {
                "合入写回失败（${e.message}），已自动回滚本批已写文件，草稿保留。"
            } else {
                "合入写回失败（${e.message}），自动回滚出现异常：${rollbackErrors.joinToString("；")}；备份位于 $DRAFT_BRANCH_DIR/$MERGED_SUBDIR/$mergeId/$BACKUPS_SUBDIR。"
            }
            return MergeResult(ok = false, message = msg)
        }

        // ── 第 4 步：写入合入记录并更新清单状态；任一步失败绝不报成功，立即回滚保留可恢复状态 ──
        runCatching { saveMergeJournal(mergeDir, record, JOURNAL_APPLIED) }
        try {
            saveRecord(mergeDir, record)
        } catch (e: Exception) {
            val rollbackErrors = rollbackAppliedFiles(applied)
            if (rollbackErrors.isEmpty()) {
                runCatching { saveMergeJournal(mergeDir, record, JOURNAL_ROLLED_BACK) }
            }
            val msg = if (rollbackErrors.isEmpty()) {
                "写入合入记录失败（${e.message}），已自动回滚本批正式文件，草稿与清单保留，可排查后重试。"
            } else {
                "写入合入记录失败（${e.message}），且自动回滚出现异常：${rollbackErrors.joinToString("；")}；请从备份 $DRAFT_BRANCH_DIR/$MERGED_SUBDIR/$mergeId/$BACKUPS_SUBDIR 恢复。"
            }
            return MergeResult(
                ok = false,
                mergeId = mergeId,
                issues = listOf(PreflightIssue(RECORD_FILE, "保存合入记录失败：${e.message}")),
                message = msg,
            )
        }

        runCatching { saveMergeJournal(mergeDir, record, JOURNAL_RECORDED) }
        val mergedPathSet = prepared.map { it.entry.relativePath }.toSet()
        for (i in entries.indices) {
            if (entries[i].relativePath in mergedPathSet) {
                entries[i] = entries[i].copy(
                    status = ReviewStatus.MERGED,
                    updatedAt = nowMs,
                    mergeId = mergeId,
                )
            }
        }
        try {
            saveManifest(dir, entries)
        } catch (e: Exception) {
            val rollbackErrors = rollbackAppliedFiles(applied)
            val markedRolledBack = if (rollbackErrors.isEmpty()) {
                runCatching { saveMergeJournal(mergeDir, record, JOURNAL_ROLLED_BACK) }
                runCatching {
                    saveRecord(mergeDir, record.copy(rolledBack = true, rolledBackAt = nowMs))
                }.isSuccess
            } else {
                false
            }
            val msg = when {
                rollbackErrors.isEmpty() && markedRolledBack ->
                    "更新草稿清单失败（${e.message}），已自动回滚本批正式文件并标记批次已退回，草稿保留可重试。"
                rollbackErrors.isEmpty() ->
                    "更新草稿清单失败（${e.message}），已自动回滚本批正式文件；合入记录 $mergeId 保留供核对，草稿可重试。"
                else ->
                    "更新草稿清单失败（${e.message}），且自动回滚出现异常：${rollbackErrors.joinToString("；")}；批次 $mergeId 的记录与备份已保留于 $DRAFT_BRANCH_DIR/$MERGED_SUBDIR/$mergeId。"
            }
            return MergeResult(
                ok = false,
                mergeId = mergeId,
                issues = listOf(PreflightIssue(MANIFEST_FILE, "保存草稿清单失败：${e.message}")),
                message = msg,
            )
        }

        runCatching { saveMergeJournal(mergeDir, record, JOURNAL_COMMITTED) }
        return MergeResult(
            ok = true,
            mergeId = mergeId,
            mergedPaths = prepared.map { it.entry.relativePath },
            message = "已合入 ${prepared.size} 份文件（批次 $mergeId），可在草稿审核页的已合入批次中退回。",
        )
    }

    private fun rollbackAppliedFiles(applied: List<PreparedMerge>): List<String> {
        val rollbackErrors = mutableListOf<String>()
        for (done in applied.asReversed()) {
            runCatching {
                if (done.entry.isNew) {
                    done.formalFile.delete()
                } else if (done.originalText != null) {
                    NovelFileSafety.replaceText(done.formalFile, done.originalText)
                }
            }.onFailure { rb ->
                rollbackErrors.add("${done.entry.relativePath}: ${rb.message}")
            }
        }
        return rollbackErrors
    }

    /** 列出已合入的批次记录（按时间倒序）。 */
    fun listMergeRecords(projectDir: File): List<MergeRecord> {
        runCatching { recoverIncompleteMerges(projectDir) }
        val mergedRoot = File(draftBranchRoot(projectDir), MERGED_SUBDIR)
        if (!mergedRoot.isDirectory) return emptyList()
        return mergedRoot.listFiles()
            ?.filter { it.isDirectory }
            ?.mapNotNull { runCatching { loadMergeRecord(it) }.getOrNull() }
            ?.sortedByDescending { it.mergedAt }
            .orEmpty()
    }

    /**
     * 退回一个已合入的批次。
     * 默认在退回前检查正式文件是否仍等于合入后的内容（防止静默覆盖用户后续手动修改）；
     * 新增文件退回时会先存一份副本到 `rolled_back/` 再移除，避免丢字。
     */
    fun rollbackMerge(
        projectDir: File,
        mergeId: String,
        force: Boolean = false,
        nowMs: Long = System.currentTimeMillis(),
    ): RollbackResult {
        val mergeDir = File(File(draftBranchRoot(projectDir), MERGED_SUBDIR), sanitizeBranchId(mergeId))
        val record = runCatching { loadMergeRecord(mergeDir) }.getOrNull()
            ?: return RollbackResult(ok = false, mergeId = mergeId, message = "找不到合入批次：$mergeId")
        if (record.rolledBack) {
            return RollbackResult(ok = false, mergeId = mergeId, message = "该批次已退回过：$mergeId")
        }

        val issues = mutableListOf<PreflightIssue>()
        for (item in record.items) {
            val formalFile = resolveFormalFile(projectDir, item.relativePath)
            if (formalFile == null) {
                issues.add(PreflightIssue(item.relativePath, "目标正式文件路径越界"))
                continue
            }
            if (!force && formalFile.isFile) {
                val curSha = runCatching { sha256Hex(readUtf8Strict(formalFile)) }.getOrNull()
                if (curSha != item.mergedSha256) {
                    issues.add(PreflightIssue(item.relativePath, "正式文件在合入后已被再次修改，拒绝静默退回覆盖"))
                    continue
                }
            }
            if (!item.isNew) {
                val backupFile = File(File(mergeDir, BACKUPS_SUBDIR), item.relativePath)
                if (!backupFile.isFile) {
                    issues.add(PreflightIssue(item.relativePath, "缺少合入前备份文件"))
                }
            }
        }
        if (issues.isNotEmpty()) {
            return RollbackResult(
                ok = false,
                mergeId = mergeId,
                issues = issues,
                message = "退回预检未通过（共 ${issues.size} 项），正式文件未改动。",
            )
        }

        val restored = mutableListOf<String>()
        val rolledBackDir = File(mergeDir, ROLLED_BACK_SUBDIR)
        return try {
            for (item in record.items) {
                val formalFile = resolveFormalFile(projectDir, item.relativePath) ?: continue
                if (item.isNew) {
                    if (formalFile.isFile) {
                        val safeCopy = File(rolledBackDir, item.relativePath)
                        NovelFileSafety.replaceText(safeCopy, readUtf8Strict(formalFile))
                        formalFile.delete()
                    }
                } else {
                    val backupFile = File(File(mergeDir, BACKUPS_SUBDIR), item.relativePath)
                    NovelFileSafety.replaceText(formalFile, readUtf8Strict(backupFile))
                }
                restored.add(item.relativePath)
            }
            saveMergeRecord(mergeDir, record.copy(rolledBack = true, rolledBackAt = nowMs))
            RollbackResult(
                ok = true,
                mergeId = mergeId,
                restoredPaths = restored,
                message = "已退回批次 $mergeId（恢复 ${restored.size} 份文件）。",
            )
        } catch (e: Exception) {
            RollbackResult(
                ok = false,
                mergeId = mergeId,
                restoredPaths = restored,
                message = "退回失败：${e.message}",
            )
        }
    }

    /** 文本的 SHA-256 十六进制哈希。 */
    fun sha256Hex(text: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(text.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    private data class PreparedMerge(
        val entry: DraftEntry,
        val formalFile: File,
        val draftText: String,
        val originalText: String?,
    )

    private fun branchDir(projectDir: File, safeBranch: String): File =
        File(File(draftBranchRoot(projectDir), BRANCHES_SUBDIR), safeBranch)

    private fun resolveFormalFile(projectDir: File, normPath: String): File? {
        if (!isValidRelativePath(normPath)) return null
        val target = File(projectDir, normPath)
        if (!NovelFileSafety.isInside(projectDir, target)) return null
        if (isInsideDraftBranchArea(projectDir, target)) return null
        return target
    }

    @Throws(IOException::class)
    private fun readUtf8Strict(file: File): String {
        val bytes = file.readBytes()
        val decoder = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        return try {
            decoder.decode(ByteBuffer.wrap(bytes)).toString()
        } catch (e: Exception) {
            throw IOException("无效 UTF-8 内容：${file.name}", e)
        }
    }

    private fun newMergeId(safeBranch: String, nowMs: Long): String {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date(nowMs))
        val suffix = (nowMs % 1000L).toString().padStart(3, '0')
        return "${stamp}_${suffix}_${safeBranch.take(24)}"
    }

    private data class ManifestLoad(
        val entries: List<DraftEntry>,
        val error: String?,
    )

    /**
     * 读取草稿清单。文件不存在是正常空清单；文件存在但解析失败、结构不对、
     * 条目路径为空/重复、状态非法，一律返回 error——绝不静默当空清单，
     * 否则下一次暂存会覆盖原清单、旧草稿变孤儿。
     */
    private fun loadManifest(branchDir: File): ManifestLoad {
        val f = File(branchDir, MANIFEST_FILE)
        if (!f.isFile) return ManifestLoad(emptyList(), null)
        return try {
            val root = JSONObject(f.readText(Charsets.UTF_8))
            val arr = root.optJSONArray("entries")
                ?: return ManifestLoad(emptyList(), "manifest.json 缺少 entries 数组")
            val entries = mutableListOf<DraftEntry>()
            val seen = mutableSetOf<String>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i)
                    ?: return ManifestLoad(emptyList(), "manifest.json 第 ${i + 1} 条不是对象")
                val rel = o.optString("relativePath", "").trim()
                if (rel.isEmpty() || !isValidRelativePath(rel)) {
                    return ManifestLoad(emptyList(), "manifest.json 第 ${i + 1} 条路径非法：$rel")
                }
                if (!seen.add(rel)) {
                    return ManifestLoad(emptyList(), "manifest.json 存在重复路径：$rel")
                }
                val statusName = o.optString("status", "")
                val status = runCatching { ReviewStatus.valueOf(statusName) }.getOrNull()
                    ?: return ManifestLoad(emptyList(), "manifest.json 第 ${i + 1} 条状态非法：$statusName")
                entries.add(
                    DraftEntry(
                        relativePath = rel,
                        isNew = o.optBoolean("isNew", false),
                        baselineSha256 = o.optString("baselineSha256", "").takeIf { it.isNotEmpty() },
                        status = status,
                        source = o.optString("source", ""),
                        revision = o.optInt("revision", 1),
                        createdAt = o.optLong("createdAt", 0L),
                        updatedAt = o.optLong("updatedAt", 0L),
                        mergeId = o.optString("mergeId", "").takeIf { it.isNotEmpty() },
                        draftSha256 = o.optString("draftSha256", "").takeIf { it.isNotEmpty() },
                    ),
                )
            }
            ManifestLoad(entries, null)
        } catch (e: Exception) {
            ManifestLoad(emptyList(), "manifest.json 解析失败：${e.message}")
        }
    }

    private fun saveManifestEntries(branchDir: File, entries: List<DraftEntry>) {
        val arr = JSONArray()
        for (e in entries) {
            arr.put(
                JSONObject()
                    .put("relativePath", e.relativePath)
                    .put("isNew", e.isNew)
                    .put("baselineSha256", e.baselineSha256 ?: "")
                    .put("status", e.status.name)
                    .put("source", e.source)
                    .put("revision", e.revision)
                    .put("createdAt", e.createdAt)
                    .put("updatedAt", e.updatedAt)
                    .put("mergeId", e.mergeId ?: "")
                    .put("draftSha256", e.draftSha256 ?: ""),
            )
        }
        val root = JSONObject().put("entries", arr)
        NovelFileSafety.replaceText(File(branchDir, MANIFEST_FILE), root.toString(2))
    }

    private data class MergeJournal(
        val mergeId: String,
        val branchId: String,
        val phase: String,
        val items: List<MergeRecordItem>,
    )

    private fun saveMergeJournal(mergeDir: File, record: MergeRecord, phase: String) {
        val arr = JSONArray()
        for (item in record.items) {
            arr.put(
                JSONObject()
                    .put("relativePath", item.relativePath)
                    .put("isNew", item.isNew)
                    .put("baselineSha256", item.baselineSha256 ?: "")
                    .put("mergedSha256", item.mergedSha256),
            )
        }
        val root = JSONObject()
            .put("mergeId", record.mergeId)
            .put("branchId", record.branchId)
            .put("phase", phase)
            .put("items", arr)
        NovelFileSafety.replaceText(File(mergeDir, JOURNAL_FILE), root.toString(2))
    }

    private fun loadMergeJournal(mergeDir: File): MergeJournal? {
        val f = File(mergeDir, JOURNAL_FILE)
        if (!f.isFile) return null
        val o = JSONObject(f.readText(Charsets.UTF_8))
        val arr = o.optJSONArray("items") ?: JSONArray()
        val items = (0 until arr.length()).mapNotNull { i ->
            val it = arr.optJSONObject(i) ?: return@mapNotNull null
            MergeRecordItem(
                relativePath = it.optString("relativePath"),
                isNew = it.optBoolean("isNew", false),
                baselineSha256 = it.optString("baselineSha256", "").takeIf { s -> s.isNotEmpty() },
                mergedSha256 = it.optString("mergedSha256", ""),
            )
        }
        return MergeJournal(
            mergeId = o.optString("mergeId"),
            branchId = o.optString("branchId"),
            phase = o.optString("phase"),
            items = items,
        )
    }

    /**
     * 恢复未完成的合入：扫描各批次 journal，凡未到 COMMITTED/ROLLED_BACK 的，
     * 要么确认已完整合入（清单已标记 MERGED 且正式文件就是合入内容），
     * 要么按备份回滚正式文件并把清单条目恢复为 APPROVED。
     * 正式文件已被后续改动（既非基线也非合入内容）时不强行覆盖，保留 journal 报错。
     */
    fun recoverIncompleteMerges(projectDir: File): List<MergeRecovery> {
        val mergedRoot = File(draftBranchRoot(projectDir), MERGED_SUBDIR)
        if (!mergedRoot.isDirectory) return emptyList()
        val results = mutableListOf<MergeRecovery>()
        val mergeDirs = mergedRoot.listFiles()?.filter { it.isDirectory }?.sortedBy { it.name }.orEmpty()
        for (mergeDir in mergeDirs) {
            val journal = runCatching { loadMergeJournal(mergeDir) }.getOrNull() ?: continue
            if (journal.phase == JOURNAL_COMMITTED || journal.phase == JOURNAL_ROLLED_BACK) continue
            if (journal.items.isEmpty()) continue
            results.add(recoverOneMerge(projectDir, mergeDir, journal))
        }
        return results
    }

    private fun recoverOneMerge(projectDir: File, mergeDir: File, journal: MergeJournal): MergeRecovery {
        val branchDir = branchDir(projectDir, sanitizeBranchId(journal.branchId))
        val manifestLoad = loadManifest(branchDir)
        if (manifestLoad.error != null) {
            return MergeRecovery(journal.mergeId, false, "批次 ${journal.mergeId} 恢复失败：草稿清单损坏（${manifestLoad.error}），journal 保留。")
        }
        fun formalSha(path: String): String? {
            val formal = resolveFormalFile(projectDir, path) ?: return null
            if (!formal.isFile) return null
            return runCatching { sha256Hex(readUtf8Strict(formal)) }.getOrNull()
        }
        val manifestCommitted = journal.items.all { item ->
            manifestLoad.entries.any {
                it.relativePath == item.relativePath &&
                    it.status == ReviewStatus.MERGED &&
                    it.mergeId == journal.mergeId
            }
        }
        val formalAllMerged = journal.items.all { formalSha(it.relativePath) == it.mergedSha256 }
        if (manifestCommitted && formalAllMerged) {
            runCatching {
                saveMergeJournal(
                    mergeDir,
                    MergeRecord(journal.mergeId, journal.branchId, 0L, false, null, journal.items),
                    JOURNAL_COMMITTED,
                )
            }
            return MergeRecovery(journal.mergeId, true, "批次 ${journal.mergeId} 已确认完整合入。")
        }

        val conflicts = mutableListOf<String>()
        for (item in journal.items) {
            val formal = resolveFormalFile(projectDir, item.relativePath)
            if (formal == null) {
                conflicts.add("${item.relativePath}：路径越界")
                continue
            }
            val curSha = formalSha(item.relativePath)
            if (item.isNew) {
                if (formal.exists() && curSha != item.mergedSha256) {
                    conflicts.add("${item.relativePath}：新增文件已被后续改动")
                }
            } else {
                if (!formal.isFile) {
                    conflicts.add("${item.relativePath}：正式文件已不存在")
                } else if (curSha != item.mergedSha256 && curSha != item.baselineSha256) {
                    conflicts.add("${item.relativePath}：正式文件已被后续改动")
                } else if (curSha == item.mergedSha256 &&
                    !File(File(mergeDir, BACKUPS_SUBDIR), item.relativePath).isFile
                ) {
                    conflicts.add("${item.relativePath}：缺少合入前备份")
                }
            }
        }
        if (conflicts.isNotEmpty()) {
            return MergeRecovery(
                journal.mergeId,
                false,
                "批次 ${journal.mergeId} 未完成合入且无法自动回滚（${conflicts.joinToString("；")}），journal 与备份保留于 $DRAFT_BRANCH_DIR/$MERGED_SUBDIR/${journal.mergeId}。",
            )
        }

        return try {
            for (item in journal.items) {
                val formal = resolveFormalFile(projectDir, item.relativePath) ?: continue
                if (item.isNew) {
                    if (formal.isFile) formal.delete()
                } else if (formalSha(item.relativePath) == item.mergedSha256) {
                    val backup = File(File(mergeDir, BACKUPS_SUBDIR), item.relativePath)
                    NovelFileSafety.replaceText(formal, readUtf8Strict(backup))
                }
            }
            val entries = manifestLoad.entries.map { entry ->
                if (entry.status == ReviewStatus.MERGED && entry.mergeId == journal.mergeId) {
                    entry.copy(status = ReviewStatus.APPROVED, mergeId = null)
                } else {
                    entry
                }
            }
            if (entries != manifestLoad.entries) {
                saveManifestEntries(branchDir, entries)
            }
            runCatching { loadMergeRecord(mergeDir) }.getOrNull()?.let { record ->
                if (!record.rolledBack) {
                    saveMergeRecord(mergeDir, record.copy(rolledBack = true, rolledBackAt = System.currentTimeMillis()))
                }
            }
            saveMergeJournal(
                mergeDir,
                MergeRecord(journal.mergeId, journal.branchId, 0L, true, null, journal.items),
                JOURNAL_ROLLED_BACK,
            )
            MergeRecovery(journal.mergeId, true, "批次 ${journal.mergeId} 未完成合入已自动回滚，草稿恢复为已通过待合入。")
        } catch (e: Exception) {
            MergeRecovery(journal.mergeId, false, "批次 ${journal.mergeId} 自动回滚失败：${e.message}，journal 保留。")
        }
    }

    private fun saveMergeRecord(mergeDir: File, record: MergeRecord) {
        val arr = JSONArray()
        for (item in record.items) {
            arr.put(
                JSONObject()
                    .put("relativePath", item.relativePath)
                    .put("isNew", item.isNew)
                    .put("baselineSha256", item.baselineSha256 ?: "")
                    .put("mergedSha256", item.mergedSha256),
            )
        }
        val root = JSONObject()
            .put("mergeId", record.mergeId)
            .put("branchId", record.branchId)
            .put("mergedAt", record.mergedAt)
            .put("rolledBack", record.rolledBack)
            .put("rolledBackAt", record.rolledBackAt ?: JSONObject.NULL)
            .put("items", arr)
        NovelFileSafety.replaceText(File(mergeDir, RECORD_FILE), root.toString(2))
    }

    private fun loadMergeRecord(mergeDir: File): MergeRecord? {
        val f = File(mergeDir, RECORD_FILE)
        if (!f.isFile) return null
        val o = JSONObject(f.readText(Charsets.UTF_8))
        val arr = o.optJSONArray("items") ?: JSONArray()
        val items = (0 until arr.length()).mapNotNull { i ->
            val it = arr.optJSONObject(i) ?: return@mapNotNull null
            MergeRecordItem(
                relativePath = it.optString("relativePath"),
                isNew = it.optBoolean("isNew", false),
                baselineSha256 = it.optString("baselineSha256", "").takeIf { s -> s.isNotEmpty() },
                mergedSha256 = it.optString("mergedSha256", ""),
            )
        }
        return MergeRecord(
            mergeId = o.optString("mergeId"),
            branchId = o.optString("branchId"),
            mergedAt = o.optLong("mergedAt", 0L),
            rolledBack = o.optBoolean("rolledBack", false),
            rolledBackAt = if (o.isNull("rolledBackAt")) null else o.optLong("rolledBackAt"),
            items = items,
        )
    }

    /** 简洁行级差异计算（LCS），用于草稿分支区逐文件审核展示。 */
    internal fun computeLineDiff(before: String, after: String): List<DiffLine> {
        val a = if (before.isEmpty()) emptyList() else before.split('\n')
        val b = if (after.isEmpty()) emptyList() else after.split('\n')
        val n = a.size
        val m = b.size
        if (n.toLong() * m.toLong() > 400_000L) {
            return buildList {
                a.forEach { add(DiffLine(DiffKind.REMOVED, it)) }
                b.forEach { add(DiffLine(DiffKind.ADDED, it)) }
            }
        }
        val dp = Array(n + 1) { IntArray(m + 1) }
        for (i in n - 1 downTo 0) {
            for (j in m - 1 downTo 0) {
                dp[i][j] = if (a[i] == b[j]) dp[i + 1][j + 1] + 1 else maxOf(dp[i + 1][j], dp[i][j + 1])
            }
        }
        val out = mutableListOf<DiffLine>()
        var i = 0
        var j = 0
        while (i < n && j < m) {
            when {
                a[i] == b[j] -> {
                    out.add(DiffLine(DiffKind.UNCHANGED, a[i]))
                    i++
                    j++
                }
                dp[i + 1][j] >= dp[i][j + 1] -> {
                    out.add(DiffLine(DiffKind.REMOVED, a[i]))
                    i++
                }
                else -> {
                    out.add(DiffLine(DiffKind.ADDED, b[j]))
                    j++
                }
            }
        }
        while (i < n) out.add(DiffLine(DiffKind.REMOVED, a[i++]))
        while (j < m) out.add(DiffLine(DiffKind.ADDED, b[j++]))
        return out
    }
}
