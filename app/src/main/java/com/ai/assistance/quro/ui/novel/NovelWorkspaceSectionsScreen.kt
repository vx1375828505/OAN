package com.ai.assistance.quro.ui.novel

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderZip
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ai.assistance.quro.R
import com.ai.assistance.quro.core.novel.NovelDraftBranchStore
import com.ai.assistance.quro.core.novel.NovelRepository
import com.ai.assistance.quro.core.novel.NovelWorkspaceZipExport
import com.ai.assistance.quro.core.novel.NovelWorkspaceZipImport
import com.ai.assistance.quro.core.novel.WorkspaceSectionTree
import com.ai.assistance.quro.ui.components.safeLaunchPicker
import com.ai.assistance.quro.ui.settings.SettingsScaffold
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * [T-novel-workspace-sections] 工作区板块页：一本书的资料目录树（只读），
 * 同时整合「草稿分支审核」入口与「只读 ZIP 导出（正文 ZIP / 项目 ZIP）」。
 */
@Composable
fun NovelWorkspaceSectionsScreen(
    workId: String,
    onBack: () -> Unit,
    onOpenChapters: () -> Unit,
    onOpenFile: (String) -> Unit,
) {
    val context = LocalContext.current
    val repository = remember(context) { NovelRepository.fromContext(context) }
    val scope = rememberCoroutineScope()

    var title by remember { mutableStateOf("") }
    var nodes by remember { mutableStateOf<List<WorkspaceSectionTree.Node>?>(null) }
    var pendingDraftCount by remember { mutableStateOf(0) }
    var showDraftReview by remember { mutableStateOf(false) }
    var isLoading by remember { mutableStateOf(true) }
    // 展开状态按相对路径记；第一层目录默认展开（见 isExpanded）。
    val expanded = remember { mutableStateMapOf<String, Boolean>() }

    var showProjectZipConfirm by remember { mutableStateOf(false) }
    var exportJob by remember { mutableStateOf<Job?>(null) }
    var exportCancelFlag by remember { mutableStateOf<AtomicBoolean?>(null) }
    var exportMode by remember { mutableStateOf<NovelWorkspaceZipExport.Mode?>(null) }
    var exportProgress by remember { mutableStateOf<NovelWorkspaceZipExport.Progress?>(null) }
    var exportMessage by remember { mutableStateOf<String?>(null) }
    var exportError by remember { mutableStateOf<String?>(null) }

    var refreshKey by remember { mutableStateOf(0) }
    var importPlan by remember { mutableStateOf<NovelWorkspaceZipImport.ImportPlan?>(null) }
    var importZipFile by remember { mutableStateOf<File?>(null) }
    var isImporting by remember { mutableStateOf(false) }
    var importMessage by remember { mutableStateOf<String?>(null) }
    var importError by remember { mutableStateOf<String?>(null) }

    fun startZipExport(mode: NovelWorkspaceZipExport.Mode) {
        if (exportJob?.isActive == true) return
        val cancelled = AtomicBoolean(false)
        exportCancelFlag = cancelled
        exportMode = mode
        exportProgress = null
        exportMessage = null
        exportError = null
        exportJob = scope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    NovelWorkspaceZipExport.exportFromWorkspace(
                        context = context,
                        repository = repository,
                        workId = workId,
                        mode = mode,
                        isCancelled = { cancelled.get() },
                        onProgress = { progress ->
                            exportProgress = progress
                        },
                    )
                }
                val shareErr = shareZipExport(context, result.file, mode)
                if (shareErr != null) {
                    exportError = shareErr
                } else {
                    exportMessage = "已生成 ${result.file.name}（${result.fileCount} 个文件，${formatSize(result.totalBytes)}）"
                }
            } catch (_: CancellationException) {
                exportMessage = "已取消导出，未保留临时文件"
            } catch (e: Exception) {
                exportError = "导出失败：${e.message ?: e.toString()}"
            } finally {
                exportJob = null
                exportCancelFlag = null
                exportMode = null
                exportProgress = null
            }
        }
    }

    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            isImporting = true
            importMessage = null
            importError = null
            try {
                val (plan, zipCopy) = withContext(Dispatchers.IO) {
                    val dir = repository.workspaceProjectDir(workId)
                        ?: throw IllegalStateException("找不到当前作品的工作区目录")
                    val copy = File(context.cacheDir, "novel-import-${System.nanoTime()}.zip")
                    val input = context.contentResolver.openInputStream(uri)
                        ?: throw IllegalStateException("无法读取所选 ZIP 文件")
                    input.use { stream ->
                        copy.outputStream().use { out -> stream.copyTo(out) }
                    }
                    NovelWorkspaceZipImport.inspect(copy, dir) to copy
                }
                importPlan = plan
                importZipFile = zipCopy
            } catch (e: Exception) {
                importError = "导入校验失败：${e.message ?: e.toString()}"
            } finally {
                isImporting = false
            }
        }
    }

    LaunchedEffect(workId, showDraftReview, refreshKey) {
        if (showDraftReview) return@LaunchedEffect
        isLoading = true
        val loaded = withContext(Dispatchers.IO) {
            val dir = repository.workspaceProjectDir(workId)
            if (dir == null) {
                Triple("", null as List<WorkspaceSectionTree.Node>?, 0)
            } else {
                val count = NovelDraftBranchStore.listBranches(dir).sumOf { branch ->
                    NovelDraftBranchStore.awaitingAuthorCount(branch.entries)
                }
                Triple(dir.name, WorkspaceSectionTree.build(dir), count)
            }
        }
        title = loaded.first
        nodes = loaded.second
        pendingDraftCount = loaded.third
        isLoading = false
    }

    if (showDraftReview) {
        NovelDraftReviewScreen(
            workId = workId,
            onBack = { showDraftReview = false },
        )
        return
    }

    fun isExpanded(n: WorkspaceSectionTree.Node): Boolean = expanded[n.relativePath] ?: (n.depth == 0)

    SettingsScaffold(
        title = title.ifBlank { stringResource(R.string.novel_sections_title) },
        onBack = onBack,
    ) {
        val tree = nodes
        when {
            isLoading -> NovelSkeletonList(rows = 4, cover = false)
            tree == null -> NovelEmptyState(
                title = stringResource(R.string.novel_chapters_not_found_title),
                body = stringResource(R.string.novel_sections_not_found_body),
            )
            else -> {
                NovelGlassSection(
                    header = "草稿分支区",
                    footer = "AI 修改与新建的文件先暂存到这里，作者逐文件查看差异并勾选确认后才会合入正式文件。",
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = NovelRhythm.touchTargetMin)
                            .clickable { showDraftReview = true }
                            .padding(horizontal = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            Icons.Filled.Folder,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                            tint = NovelAccent,
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "打开草稿审核页",
                                style = MaterialTheme.typography.bodyMedium,
                                color = NovelTextPrimary,
                            )
                            Text(
                                text = if (pendingDraftCount > 0) "当前有 $pendingDraftCount 份待审或未合入草稿" else "暂无待审草稿",
                                style = MaterialTheme.typography.labelSmall,
                                color = NovelTextSecondary,
                            )
                        }
                        Icon(
                            Icons.Filled.ChevronRight,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                            tint = NovelTextTertiary,
                        )
                    }
                }

                val isExporting = exportJob?.isActive == true
                NovelGlassSection(
                    header = "导出与打包（只读）",
                    footer = "正文压缩包仅含正式正文目录，不含草稿；项目压缩包仅含当前作品目录（含草稿与归档），不会修改源目录任何文件。",
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            OutlinedButton(
                                onClick = { startZipExport(NovelWorkspaceZipExport.Mode.PROSE) },
                                enabled = !isExporting,
                                modifier = Modifier.weight(1f),
                            ) {
                                Icon(Icons.Filled.Archive, contentDescription = null, modifier = Modifier.size(16.dp))
                                Text(
                                    text = " 导出正文 ZIP",
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Button(
                                onClick = { showProjectZipConfirm = true },
                                enabled = !isExporting,
                                modifier = Modifier.weight(1f),
                            ) {
                                Icon(Icons.Filled.FolderZip, contentDescription = null, modifier = Modifier.size(16.dp))
                                Text(
                                    text = " 打包项目 ZIP",
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        OutlinedButton(
                            onClick = {
                                importLauncher.safeLaunchPicker(
                                    arrayOf("application/zip", "application/x-zip-compressed"),
                                    context,
                                    "NovelWorkspaceSections",
                                )
                            },
                            enabled = !isExporting && !isImporting,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Icon(Icons.Filled.FolderZip, contentDescription = null, modifier = Modifier.size(16.dp))
                            Text(" 导入项目 ZIP 到当前作品")
                        }
                        importError?.let { err ->
                            Text(
                                text = err,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                        importMessage?.let { msg ->
                            Text(
                                text = msg,
                                style = MaterialTheme.typography.labelSmall,
                                color = NovelTextSecondary,
                            )
                        }
                        if (isExporting) {
                            val p = exportProgress
                            val fraction = if (p != null && p.totalFiles > 0) {
                                (p.doneFiles.toFloat() / p.totalFiles.toFloat()).coerceIn(0f, 1f)
                            } else {
                                null
                            }
                            if (fraction != null) {
                                LinearProgressIndicator(
                                    progress = { fraction },
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            } else {
                                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = when {
                                        p != null -> "正在打包${exportMode?.label.orEmpty()} ${p.doneFiles}/${p.totalFiles}：${p.currentEntry}"
                                        else -> "正在准备打包${exportMode?.label.orEmpty()}…"
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = NovelTextSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                TextButton(onClick = {
                                    exportCancelFlag?.set(true)
                                    exportJob?.cancel()
                                }) {
                                    Text("取消")
                                }
                            }
                        }
                        exportError?.let { err ->
                            Text(
                                text = err,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                        exportMessage?.let { msg ->
                            Text(
                                text = msg,
                                style = MaterialTheme.typography.labelSmall,
                                color = NovelTextSecondary,
                            )
                        }
                    }
                }

                if (tree.isEmpty()) {
                    NovelEmptyState(
                        title = stringResource(R.string.novel_sections_empty_title),
                        body = stringResource(R.string.novel_sections_empty_body),
                    )
                } else {
                    NovelGlassSection(
                        header = stringResource(R.string.novel_sections_header),
                        footer = stringResource(R.string.novel_sections_footer),
                    ) {
                        val rows = buildList<WorkspaceSectionTree.Node> {
                            fun walk(list: List<WorkspaceSectionTree.Node>) {
                                list.forEach { n ->
                                    add(n)
                                    if (n.isDirectory && !n.isTextDir && isExpanded(n)) walk(n.children)
                                }
                            }
                            walk(tree)
                        }
                        rows.forEach { n ->
                            SectionRow(
                                node = n,
                                expanded = isExpanded(n),
                                onClick = {
                                    when {
                                        n.isTextDir -> onOpenChapters()
                                        n.isDirectory -> expanded[n.relativePath] = !isExpanded(n)
                                        n.viewable -> onOpenFile(n.relativePath)
                                        else -> Unit
                                    }
                                },
                            )
                        }
                    }
                }
            }
        }
    }

    val plan = importPlan
    val zipCopy = importZipFile
    if (plan != null && zipCopy != null) {
        AlertDialog(
            onDismissRequest = {
                if (!isImporting) {
                    importPlan = null
                    importZipFile = null
                    zipCopy.delete()
                }
            },
            title = { Text("确认导入项目 ZIP？") },
            text = {
                val conflictLines = plan.conflicts.take(10).joinToString("\n") { "• ${it.relativePath}" }
                Text(
                    buildString {
                        append("将导入 ${plan.fileCount} 份文件到当前作品目录。")
                        if (plan.conflicts.isNotEmpty()) {
                            append("\n其中 ${plan.conflicts.size} 份将覆盖现有正式文件：\n")
                            append(conflictLines)
                            if (plan.conflicts.size > 10) append("\n……等共 ${plan.conflicts.size} 份")
                        }
                        if (plan.skipped.isNotEmpty()) {
                            append("\n跳过 ${plan.skipped.size} 项隐藏或草稿分支区条目，不会导入。")
                        }
                    },
                )
            },
            confirmButton = {
                TextButton(
                    enabled = !isImporting,
                    onClick = {
                        scope.launch {
                            isImporting = true
                            importError = null
                            try {
                                val result = withContext(Dispatchers.IO) {
                                    val dir = repository.workspaceProjectDir(workId)
                                        ?: throw IllegalStateException("找不到当前作品的工作区目录")
                                    NovelWorkspaceZipImport.importProjectZip(
                                        zipFile = zipCopy,
                                        projectDir = dir,
                                        overwriteConfirmed = true,
                                    )
                                }
                                importMessage = "已导入 ${result.importedFiles} 份文件" +
                                    if (result.overwrittenFiles > 0) "（覆盖 ${result.overwrittenFiles} 份）" else ""
                                importPlan = null
                                importZipFile = null
                                refreshKey++
                            } catch (e: Exception) {
                                importError = "导入失败：${e.message ?: e.toString()}"
                            } finally {
                                isImporting = false
                                zipCopy.delete()
                            }
                        }
                    },
                ) {
                    Text(if (plan.conflicts.isNotEmpty()) "确认覆盖并导入" else "确认导入")
                }
            },
            dismissButton = {
                TextButton(
                    enabled = !isImporting,
                    onClick = {
                        importPlan = null
                        importZipFile = null
                        zipCopy.delete()
                    },
                ) {
                    Text("取消")
                }
            },
        )
    }

    if (showProjectZipConfirm) {
        AlertDialog(
            onDismissRequest = { showProjectZipConfirm = false },
            title = { Text("确认打包当前项目？") },
            text = {
                Text("将打包当前作品目录内的全部文件，包含正文、资料、设定、草稿和归档（不含其他作品及应用私有设置）。整个过程只读，不会改动源文件。")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showProjectZipConfirm = false
                        startZipExport(NovelWorkspaceZipExport.Mode.PROJECT)
                    },
                ) {
                    Text("开始打包")
                }
            },
            dismissButton = {
                TextButton(onClick = { showProjectZipConfirm = false }) {
                    Text("取消")
                }
            },
        )
    }
}

/** 把导出的 ZIP 交给系统分享/保存面板（存到文件、发微信、发邮箱等）。 */
private fun shareZipExport(
    context: android.content.Context,
    file: File,
    mode: NovelWorkspaceZipExport.Mode,
): String? = try {
    val uri = androidx.core.content.FileProvider.getUriForFile(
        context,
        "${context.packageName}.fileprovider",
        file,
    )
    val intent = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
        type = "application/zip"
        putExtra(android.content.Intent.EXTRA_STREAM, uri)
        putExtra(android.content.Intent.EXTRA_SUBJECT, file.name)
        clipData = android.content.ClipData.newRawUri(file.name, uri)
        addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    val chooser = android.content.Intent.createChooser(intent, "分享${mode.label} ZIP")
    chooser.addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
    if (context !is android.app.Activity) chooser.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
    context.startActivity(chooser)
    null
} catch (e: Exception) {
    "无法调起系统分享：${e.message ?: e.toString()}"
}

@Composable
private fun SectionRow(
    node: WorkspaceSectionTree.Node,
    expanded: Boolean,
    onClick: () -> Unit,
) {
    val clickable = node.isDirectory || node.viewable
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = NovelRhythm.touchTargetMin)
            .then(if (clickable) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(start = 12.dp + NovelRhythm.treeIndent * node.depth, end = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        val icon = when {
            node.isTextDir -> Icons.AutoMirrored.Filled.MenuBook
            node.isDirectory -> Icons.Filled.Folder
            else -> Icons.Filled.Description
        }
        Icon(
            icon,
            contentDescription = null,
            modifier = Modifier.size(18.dp),
            tint = if (node.isDirectory) NovelAccent else NovelTextSecondary,
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = node.name,
                style = MaterialTheme.typography.bodyMedium,
                color = if (clickable) NovelTextPrimary else NovelTextTertiary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val sub = when {
                node.isTextDir -> stringResource(R.string.novel_sections_text_dir_hint)
                node.truncated -> stringResource(R.string.novel_sections_truncated)
                !node.isDirectory && !node.viewable -> stringResource(R.string.novel_sections_not_viewable)
                else -> null
            }
            if (sub != null) {
                Text(
                    text = sub,
                    style = MaterialTheme.typography.labelSmall,
                    color = NovelTextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (node.readOnly && node.isDirectory) {
            Icon(
                Icons.Filled.Lock,
                contentDescription = stringResource(R.string.novel_sections_read_only),
                modifier = Modifier.size(14.dp),
                tint = NovelTextSecondary,
            )
        }
        if (!node.isDirectory) {
            Text(
                text = formatSize(node.sizeBytes),
                style = MaterialTheme.typography.labelSmall,
                color = NovelTextTertiary,
            )
        } else if (!node.isTextDir) {
            Icon(
                if (expanded) Icons.Filled.ExpandMore else Icons.Filled.ChevronRight,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
                tint = NovelTextTertiary,
            )
        } else {
            Icon(
                Icons.Filled.ChevronRight,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
                tint = NovelTextTertiary,
            )
        }
    }
}

/** 文件大小：只给个量级，不需要精确到字节。 */
private fun formatSize(bytes: Long): String = when {
    bytes < 1024 -> "$bytes B"
    bytes < 1024 * 1024 -> "${bytes / 1024} KB"
    else -> String.format(java.util.Locale.ROOT, "%.1f MB", bytes / 1024.0 / 1024.0)
}

/**
 * [T-novel-workspace-sections] 板块页里点开的一个资料文件（只读）。
 *
 * 只能看这本书目录里面的文件（路径经 [WorkspaceSectionTree.resolveInside] 守住）；
 * 超过 [MAX_VIEW_BYTES] 不整读，直接说明太大，免得把界面卡死。
 */
@Composable
fun NovelWorkspaceFileScreen(
    workId: String,
    relativePath: String,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val repository = remember(context) { NovelRepository.fromContext(context) }

    var text by remember(workId, relativePath) { mutableStateOf<String?>(null) }
    var error by remember(workId, relativePath) { mutableStateOf<String?>(null) }
    var isLoading by remember(workId, relativePath) { mutableStateOf(true) }
    val tooBig = stringResource(R.string.novel_sections_file_too_big)
    val missing = stringResource(R.string.novel_sections_file_missing)

    LaunchedEffect(workId, relativePath) {
        isLoading = true
        val result = withContext(Dispatchers.IO) {
            val dir = repository.workspaceProjectDir(workId)
            val f = dir?.let { WorkspaceSectionTree.resolveInside(it, relativePath) }
            when {
                f == null -> Result.failure<String>(IllegalStateException(missing))
                f.length() > MAX_VIEW_BYTES -> Result.failure<String>(IllegalStateException(tooBig))
                else -> runCatching { f.readText(Charsets.UTF_8) }
            }
        }
        text = result.getOrNull()
        error = result.exceptionOrNull()?.let { it.message ?: it.toString() }
        isLoading = false
    }

    SettingsScaffold(
        title = relativePath.substringAfterLast('/'),
        onBack = onBack,
    ) {
        when {
            isLoading -> NovelPaperSkeleton()
            error != null -> NovelEmptyState(
                title = stringResource(R.string.novel_sections_file_error_title),
                body = error.orEmpty(),
            )
            else -> NovelGlassSection(header = relativePath.substringBeforeLast('/', "").ifEmpty { null }) {
                SelectionContainer {
                    Text(
                        text = text.orEmpty().ifEmpty { stringResource(R.string.novel_sections_file_empty) },
                        style = MaterialTheme.typography.bodyMedium,
                        color = NovelTextPrimary,
                        modifier = Modifier.padding(16.dp),
                    )
                }
            }
        }
    }
}

/** 单个资料文件在软件里能看的上限：模板里最大的规则卡几十 KB，1MB 绰绰有余。 */
private const val MAX_VIEW_BYTES = 1L * 1024 * 1024
