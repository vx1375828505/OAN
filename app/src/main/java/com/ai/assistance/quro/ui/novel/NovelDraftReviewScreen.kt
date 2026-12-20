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

    var projectDir by remember { mutableStateOf<File?>(null) }
    var branches by remember { mutableStateOf<List<NovelDraftBranchStore.DraftBranch>>(emptyList()) }
    var isLoading by remember { mutableStateOf(true) }
    var isBusy by remember { mutableStateOf(false) }

    // key = "$branchId::$relativePath"
    val selected = remember { mutableStateMapOf<String, Boolean>() }
    val diffs = remember { mutableStateMapOf<String, NovelDraftBranchStore.FileDiff>() }
    val expandedDiffs = remember { mutableStateMapOf<String, Boolean>() }

    var pendingMergeBranch by remember { mutableStateOf<Pair<String, Set<String>>?>(null) }
    var statusMessage by remember { mutableStateOf<String?>(null) }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    fun entryKey(branchId: String, path: String) = "$branchId::$path"

    fun reload() {
        scope.launch {
            isLoading = true
            val loaded = withContext(Dispatchers.IO) {
                val dir = repository.workspaceProjectDir(workId)
                val list = dir?.let { NovelDraftBranchStore.listBranches(it) }.orEmpty()
                dir to list
            }
            projectDir = loaded.first
            branches = loaded.second
            // 同步默认勾选：仅 APPROVED 默认勾选，PENDING/REJECTED 默认不勾选
            loaded.second.forEach { branch ->
                branch.entries.forEach { e ->
                    val k = entryKey(branch.branchId, e.relativePath)
                    if (e.status == NovelDraftBranchStore.ReviewStatus.MERGED ||
                        e.status == NovelDraftBranchStore.ReviewStatus.REJECTED
                    ) {
                        selected[k] = false
                    } else if (k !in selected) {
                        selected[k] = (e.status == NovelDraftBranchStore.ReviewStatus.APPROVED)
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
            branches.isEmpty() || branches.all { b ->
                b.entries.none { it.status != NovelDraftBranchStore.ReviewStatus.MERGED }
            } -> {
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
                                                        text = "……（差异共 ${diff.lines.size} 行，已截断前 $MAX_DIFF_PREVIEW_LINES 行预览）",
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = NovelTextSecondary,
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }

                            Button(
                                enabled = checkedPaths.isNotEmpty() && !isBusy,
                                onClick = { pendingMergeBranch = branch.branchId to checkedPaths },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text("确认合入已勾选（${checkedPaths.size} 份）")
                            }
                        }
                    }
                }
            }
        }
    }

    val confirmTarget = pendingMergeBranch
    if (confirmTarget != null && projectDir != null) {
        val (branchId, paths) = confirmTarget
        AlertDialog(
            onDismissRequest = { pendingMergeBranch = null },
            title = { Text("确认合入所选草稿？") },
            text = {
                Text("将把分支 $branchId 中已勾选的 ${paths.size} 份草稿写入正式目录。未勾选和已拒绝的文件不会改动；若任一文件校验失败或保存记录失败，将中止并回滚。")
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
                                NovelDraftBranchStore.mergeApproved(
                                    projectDir = dir,
                                    branchId = branchId,
                                    selectedPaths = paths,
                                )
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

private const val MAX_DIFF_PREVIEW_LINES = 200
