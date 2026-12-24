package com.ai.assistance.quro.ui.novel

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Difference
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ai.assistance.quro.core.novel.NovelDraftBranchStore
import com.ai.assistance.quro.core.novel.NovelRepository
import com.ai.assistance.quro.ui.settings.SettingsScaffold
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 草稿分支区审核页：
 * - 逐分支、逐文件展示草稿条目与逐行差异；
 * - 支持逐文件勾选与拒绝（未勾选或已拒绝的文件不会写回正式文件）；
 * - 只有作者点击「确认合入已勾选」并在弹窗二次确认后，才调用 [NovelDraftBranchStore.mergeApproved] 合入所选文件；
 * - 预检失败或写回/清单保存失败时如实展示错误信息，绝不误报成功。
 */
@Composable
fun NovelDraftReviewScreen(
    workId: String,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val repository = remember(context) { NovelRepository.fromContext(context) }
    val scope = rememberCoroutineScope()

    var projectDir by remember(workId) { mutableStateOf<File?>(null) }
    var branches by remember(workId) { mutableStateOf<List<NovelDraftBranchStore.DraftBranch>>(emptyList()) }
    var mergeRecords by remember(workId) { mutableStateOf<List<NovelDraftBranchStore.MergeRecord>>(emptyList()) }
    var isLoading by remember(workId) { mutableStateOf(true) }
    var isBusy by remember(workId) { mutableStateOf(false) }

    val selected = remember(workId) { mutableStateMapOf<String, Boolean>() }
    // 勾选绑定的草稿版本：后台暂存新版后旧勾选自动失效，必须重新看过再勾。
    val selectedRevision = remember(workId) { mutableStateMapOf<String, Int>() }
    val diffs = remember(workId) { mutableStateMapOf<String, NovelDraftBranchStore.FileDiff>() }
    val expandedDiffs = remember(workId) { mutableStateMapOf<String, Boolean>() }

    var pendingMergeBranch by remember(workId) {
        mutableStateOf<Pair<String, List<NovelDraftBranchStore.MergeSelection>>?>(null)
    }
    var statusMessage by remember(workId) { mutableStateOf<String?>(null) }
    var errorMessage by remember(workId) { mutableStateOf<String?>(null) }

    fun entryKey(branchId: String, path: String) = "$branchId::$path"

    fun reload() {
        scope.launch {
            isLoading = true
            val loaded = withContext(Dispatchers.IO) {
                val dir = repository.workspaceProjectDir(workId)
                val list = dir?.let { NovelDraftBranchStore.listBranches(it) }.orEmpty()
                val records = dir?.let { NovelDraftBranchStore.listMergeRecords(it) }.orEmpty()
                Triple(dir, list, records)
            }
            projectDir = loaded.first
            branches = loaded.second
            mergeRecords = loaded.third
            loaded.second.forEach { branch ->
                branch.entries.forEach { e ->
                    val k = entryKey(branch.branchId, e.relativePath)
                    if (e.status == NovelDraftBranchStore.ReviewStatus.MERGED ||
                        e.status == NovelDraftBranchStore.ReviewStatus.REJECTED
                    ) {
                        selected[k] = false
                    } else if (selected[k] == true && selectedRevision[k] != e.revision) {
                        // 草稿在勾选后被后台更新：取消勾选，作者重新审核新版。
                        selected[k] = false
                        selectedRevision.remove(k)
                        diffs.remove(k)
                        expandedDiffs[k] = false
                    } else if (k !in selected) {
                        selected[k] = (e.status == NovelDraftBranchStore.ReviewStatus.APPROVED)
                        if (selected[k] == true) selectedRevision[k] = e.revision
                    }
                }
            }
            isLoading = false
        }
    }

    LaunchedEffect(workId) {
        reload()
    }

    SettingsScaffold(
        title = "草稿分支审核",
        onBack = onBack,
    ) {
        val dir = projectDir
        when {
            isLoading -> NovelSkeletonList(rows = 4, cover = false)
            dir == null -> NovelEmptyState(
                title = "找不到绑定作品目录",
                body = "当前作品未绑定工作区目录，无法加载草稿分支区。",
            )
            (branches.isEmpty() || branches.all { b ->
                b.entries.none { it.status != NovelDraftBranchStore.ReviewStatus.MERGED }
            }) && branches.none { it.manifestError != null } -> {
                statusMessage?.let { msg ->
                    NovelGlassSection(header = "处理结果") {
                        Text(
                            text = msg,
                            style = MaterialTheme.typography.bodySmall,
                            color = NovelTextPrimary,
                            modifier = Modifier.padding(12.dp),
                        )
                    }
                }
                NovelEmptyState(
                    title = "当前没有待审草稿",
                    body = "AI 修改或新建的作品文件会先暂存到这里，不会直接改动正式文件。",
                )
                MergeRecordsSection(
                    records = mergeRecords,
                    isBusy = isBusy,
                    onRollback = { mergeId ->
                        scope.launch {
                            isBusy = true
                            val result = withContext(Dispatchers.IO) {
                                NovelDraftBranchStore.rollbackMerge(dir, mergeId)
                            }
                            isBusy = false
                            if (result.ok) {
                                statusMessage = result.message
                                errorMessage = null
                            } else {
                                errorMessage = result.message
                            }
                            reload()
                        }
                    },
                )
            }
            else -> {
                errorMessage?.let { err ->
                    NovelGlassSection(header = "合入失败 / 校验未通过") {
                        Text(
                            text = err,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.padding(12.dp),
                        )
                    }
                }
                statusMessage?.let { msg ->
                    NovelGlassSection(header = "处理结果") {
                        Text(
                            text = msg,
                            style = MaterialTheme.typography.bodySmall,
                            color = NovelTextPrimary,
                            modifier = Modifier.padding(12.dp),
                        )
                    }
                }

                branches.filter { it.manifestError != null }.forEach { branch ->
                    NovelGlassSection(header = "分支 ${branch.branchId} 清单损坏") {
                        Text(
                            text = "该分支的 manifest.json 已损坏，草稿清单不可信，已暂停暂存与合入，原清单与草稿文件均保留未动。错误：${branch.manifestError}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.padding(12.dp),
                        )
                    }
                }

                branches.forEach { branch ->
                    val reviewable = branch.entries.filter { it.status != NovelDraftBranchStore.ReviewStatus.MERGED }
                    if (reviewable.isEmpty()) return@forEach

                    val checkedPaths = reviewable
                        .filter { it.status != NovelDraftBranchStore.ReviewStatus.REJECTED }
                        .filter { selected[entryKey(branch.branchId, it.relativePath)] == true }
                        .map { it.relativePath }
                        .toSet()

                    NovelGlassSection(
                        header = "分支：${branch.branchId}（待审 ${reviewable.size} 份）",
                        footer = "未勾选或已拒绝的文件不会写入正式目录；确认前正式文件保持只读。",
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 8.dp, vertical = 6.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            reviewable.forEach { entry ->
                                val k = entryKey(branch.branchId, entry.relativePath)
                                val isRejected = entry.status == NovelDraftBranchStore.ReviewStatus.REJECTED
                                val isChecked = !isRejected && (selected[k] == true)
                                val diffExpanded = expandedDiffs[k] == true

                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .background(
                                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.25f),
                                            shape = RoundedCornerShape(10.dp),
                                        )
                                        .padding(horizontal = 8.dp, vertical = 6.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Checkbox(
                                            checked = isChecked,
                                            enabled = !isRejected && !isBusy,
                                            onCheckedChange = { checked ->
                                                selected[k] = checked
                                                if (checked) {
                                                    selectedRevision[k] = entry.revision
                                                } else {
                                                    selectedRevision.remove(k)
                                                }
                                            },
                                        )
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = entry.relativePath,
                                                style = MaterialTheme.typography.bodyMedium,
                                                color = NovelTextPrimary,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            val kindLabel = if (entry.isNew) "新增" else "修改"
                                            val statusLabel = when (entry.status) {
                                                NovelDraftBranchStore.ReviewStatus.PENDING -> "待审"
                                                NovelDraftBranchStore.ReviewStatus.APPROVED -> "已通过"
                                                NovelDraftBranchStore.ReviewStatus.REJECTED -> "已拒绝"
                                                NovelDraftBranchStore.ReviewStatus.MERGED -> "已合入"
                                            }
                                            Text(
                                                text = "$kindLabel · $statusLabel · 第 ${entry.revision} 版 · ${entry.source}",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = if (isRejected) MaterialTheme.colorScheme.error else NovelTextSecondary,
                                            )
                                        }
                                    }

                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        OutlinedButton(
                                            enabled = !isBusy,
                                            onClick = {
                                                if (diffExpanded) {
                                                    expandedDiffs[k] = false
                                                } else {
                                                    scope.launch {
                                                        val loadedDiff = withContext(Dispatchers.IO) {
                                                            NovelDraftBranchStore.diffFor(dir, branch.branchId, entry.relativePath)
                                                        }
                                                        if (loadedDiff != null) {
                                                            diffs[k] = loadedDiff
                                                            expandedDiffs[k] = true
                                                        } else {
                                                            errorMessage = "无法读取 ${entry.relativePath} 的差异"
                                                        }
                                                    }
                                                }
                                            },
                                        ) {
                                            Icon(Icons.Filled.Difference, contentDescription = null, modifier = Modifier.size(16.dp))
                                            Text(if (diffExpanded) " 收起差异" else " 查看差异")
                                        }

                                        TextButton(
                                            enabled = !isBusy,
                                            onClick = {
                                                val targetStatus = if (isRejected) {
                                                    NovelDraftBranchStore.ReviewStatus.PENDING
                                                } else {
                                                    NovelDraftBranchStore.ReviewStatus.REJECTED
                                                }
                                                scope.launch {
                                                    isBusy = true
                                                    val ok = withContext(Dispatchers.IO) {
                                                        NovelDraftBranchStore.setReviewStatus(
                                                            projectDir = dir,
                                                            branchId = branch.branchId,
                                                            relativePath = entry.relativePath,
                                                            status = targetStatus,
                                                        )
                                                    }
                                                    isBusy = false
                                                    if (ok) {
                                                        if (targetStatus == NovelDraftBranchStore.ReviewStatus.REJECTED) {
                                                            selected[k] = false
                                                        }
                                                        errorMessage = null
                                                        reload()
                                                    } else {
                                                        errorMessage = "更新 ${entry.relativePath} 状态失败"
                                                    }
                                                }
                                            },
                                        ) {
                                            Text(if (isRejected) "恢复待审" else "拒绝")
                                        }
                                    }

                                    if (diffExpanded) {
                                        val diff = diffs[k]
                                        if (diff != null) {
                                            Column(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .background(
                                                        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.8f),
                                                        shape = RoundedCornerShape(6.dp),
                                                    )
                                                    .padding(8.dp),
                                                verticalArrangement = Arrangement.spacedBy(2.dp),
                                            ) {
                                                diff.lines.take(MAX_DIFF_PREVIEW_LINES).forEach { line ->
                                                    val (prefix, bg, fg) = when (line.kind) {
                                                        NovelDraftBranchStore.DiffKind.ADDED ->
                                                            Triple("+", Color(0x2234A853), NovelTextPrimary)
                                                        NovelDraftBranchStore.DiffKind.REMOVED ->
                                                            Triple("-", Color(0x22EA4335), MaterialTheme.colorScheme.error)
                                                        NovelDraftBranchStore.DiffKind.UNCHANGED ->
                                                            Triple(" ", Color.Transparent, NovelTextTertiary)
                                                    }
                                                    Text(
                                                        text = "$prefix ${line.text}",
                                                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                                        color = fg,
                                                        modifier = Modifier
                                                            .fillMaxWidth()
                                                            .background(bg)
                                                            .padding(horizontal = 4.dp, vertical = 1.dp),
                                                    )
                                                }
                                                if (diff.lines.size > MAX_DIFF_PREVIEW_LINES) {
                                                    Text(
                                                        text = "……（差异共 ${diff.lines.size} 行，预览只显示前 $MAX_DIFF_PREVIEW_LINES 行；合入绑定本版内容哈希，确认弹窗会列明版本与哈希，未预览部分请谨慎确认）",
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = MaterialTheme.colorScheme.error,
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }

                            Button(
                                enabled = checkedPaths.isNotEmpty() && !isBusy,
                                onClick = {
                                    // 确认时点就绑定作者看到的版本与哈希，弹窗期间后台改动会被合入校验拒绝。
                                    val selections = reviewable
                                        .filter { it.relativePath in checkedPaths }
                                        .map { e ->
                                            NovelDraftBranchStore.MergeSelection(
                                                relativePath = e.relativePath,
                                                revision = e.revision,
                                                draftSha256 = e.draftSha256,
                                            )
                                        }
                                    pendingMergeBranch = branch.branchId to selections
                                },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text("确认合入已勾选（${checkedPaths.size} 份）")
                            }
                        }
                    }
                }

                MergeRecordsSection(
                    records = mergeRecords,
                    isBusy = isBusy,
                    onRollback = { mergeId ->
                        scope.launch {
                            isBusy = true
                            val result = withContext(Dispatchers.IO) {
                                NovelDraftBranchStore.rollbackMerge(dir, mergeId)
                            }
                            isBusy = false
                            if (result.ok) {
                                statusMessage = result.message
                                errorMessage = null
                            } else {
                                errorMessage = result.message
                            }
                            reload()
                        }
                    },
                )
            }
        }
    }

    val confirmTarget = pendingMergeBranch
    if (confirmTarget != null && projectDir != null) {
        val (branchId, selections) = confirmTarget
        val paths = selections.map { it.relativePath }.toSet()
        AlertDialog(
            onDismissRequest = { pendingMergeBranch = null },
            title = { Text("确认合入所选草稿？") },
            text = {
                val lines = selections.sortedBy { it.relativePath }.map { sel ->
                    "• ${sel.relativePath}（第 ${sel.revision} 版，哈希 ${sel.draftSha256?.take(8) ?: "待绑定"}）"
                }
                Text(
                    "将把分支 $branchId 中已勾选的 ${paths.size} 份草稿写入正式目录，合入绑定以下版本与内容哈希，草稿若已被后台改动将拒绝合入并要求重新审核：\n" +
                        lines.joinToString("\n") +
                        "\n未勾选和已拒绝的文件不会改动；若任一文件校验失败或保存记录失败，将中止并回滚。",
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingMergeBranch = null
                        val dir = projectDir ?: return@TextButton
                        scope.launch {
                            isBusy = true
                            statusMessage = null
                            errorMessage = null
                            val result = withContext(Dispatchers.IO) {
                                // 作者勾选 + 二次确认即批准：先逐份批准，再按确认时绑定的版本/哈希合入；
                                // 旧清单无哈希时以批准前当前内容补绑定，版本仍按确认时点校验。
                                val expected = selections.map { sel ->
                                    if (sel.draftSha256 != null) {
                                        sel
                                    } else {
                                        sel.copy(
                                            draftSha256 = NovelDraftBranchStore.draftContentSha256(
                                                dir, branchId, sel.relativePath,
                                            ),
                                        )
                                    }
                                }
                                val approveFailed = paths.any { path ->
                                    !NovelDraftBranchStore.setReviewStatus(
                                        projectDir = dir,
                                        branchId = branchId,
                                        relativePath = path,
                                        status = NovelDraftBranchStore.ReviewStatus.APPROVED,
                                    )
                                }
                                if (approveFailed) {
                                    NovelDraftBranchStore.MergeResult(
                                        ok = false,
                                        message = "批准绑定草稿版本失败，已中止合入，正式文件未改动。",
                                    )
                                } else {
                                    NovelDraftBranchStore.mergeApproved(
                                        projectDir = dir,
                                        branchId = branchId,
                                        selectedPaths = paths,
                                        expectedSelections = expected,
                                    )
                                }
                            }
                            isBusy = false
                            if (result.ok) {
                                statusMessage = result.message
                                errorMessage = null
                            } else {
                                val detail = if (result.issues.isNotEmpty()) {
                                    "\n" + result.issues.joinToString("\n") { "• ${it.relativePath}：${it.reason}" }
                                } else {
                                    ""
                                }
                                errorMessage = result.message + detail
                            }
                            reload()
                        }
                    },
                ) {
                    Text("确认合入")
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingMergeBranch = null }) {
                    Text("取消")
                }
            },
        )
    }
}

/**
 * 已合入批次与退回入口：合入成功消息承诺可按批次退回，这里就是生产入口。
 * 退回前二次确认；正式文件合入后又被改动时后端会拒绝静默覆盖。
 */
@Composable
private fun MergeRecordsSection(
    records: List<NovelDraftBranchStore.MergeRecord>,
    isBusy: Boolean,
    onRollback: (String) -> Unit,
) {
    val active = records.filter { !it.rolledBack }
    if (active.isEmpty()) return
    var pendingRollback by remember { mutableStateOf<NovelDraftBranchStore.MergeRecord?>(null) }
    NovelGlassSection(
        header = "已合入批次（${active.size}）",
        footer = "退回会把正式文件恢复到合入前内容；合入后又被改动的文件会拒绝退回，不会静默覆盖。",
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            active.forEach { record ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "批次 ${record.mergeId}",
                            style = MaterialTheme.typography.bodyMedium,
                            color = NovelTextPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = "分支 ${record.branchId} · ${record.items.size} 份文件",
                            style = MaterialTheme.typography.labelSmall,
                            color = NovelTextSecondary,
                        )
                    }
                    OutlinedButton(
                        enabled = !isBusy,
                        onClick = { pendingRollback = record },
                    ) {
                        Text("退回")
                    }
                }
            }
        }
    }
    val target = pendingRollback
    if (target != null) {
        AlertDialog(
            onDismissRequest = { pendingRollback = null },
            title = { Text("确认退回合入批次？") },
            text = {
                Text("将退回批次 ${target.mergeId} 的 ${target.items.size} 份文件：修改过的文件恢复合入前内容，新增文件先存副本再移除。合入后又被改动的文件会中止退回。")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingRollback = null
                        onRollback(target.mergeId)
                    },
                ) {
                    Text("确认退回")
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingRollback = null }) {
                    Text("取消")
                }
            },
        )
    }
}

private const val MAX_DIFF_PREVIEW_LINES = 200
