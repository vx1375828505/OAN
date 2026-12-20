package com.ai.assistance.quro.ui.novel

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
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import com.ai.assistance.quro.core.novel.WorkspaceSectionTree
import com.ai.assistance.quro.ui.settings.SettingsScaffold
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * [T-novel-workspace-sections] 工作区板块页：一本书的资料目录树（只读）。
 *
 * 一本书的项目目录里，除了正文还有「项目中枢」「核心资料库」这些板块：设定、大纲、剧情记忆、
 * 精修规则、词库。这一页把它们按目录原样列出来，点文件就能在软件里看内容。
 *
 * - 第一层目录默认展开，更深的点了才展开（模板有 40 多个文件，全展开一屏看不完）。
 * - `正文/` 只放一个指针，点了去章节目录页：章节有自己的序号、字数与改名守卫。
 * - `词造数据库` 标「只读」：2026-12-08 拍板词库本体不手改，只经 `novel_lexicon` 取用。
 * - 第一版整页都不写文件；要改资料让 AI 改，或用文件管理器自己改。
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

    var title by remember { mutableStateOf("") }
    var nodes by remember { mutableStateOf<List<WorkspaceSectionTree.Node>?>(null) }
    var pendingDraftCount by remember { mutableStateOf(0) }
    var showDraftReview by remember { mutableStateOf(false) }
    var isLoading by remember { mutableStateOf(true) }
    // 展开状态按相对路径记；第一层目录默认展开（见 isExpanded）。
    val expanded = remember { mutableStateMapOf<String, Boolean>() }

    LaunchedEffect(workId, showDraftReview) {
        if (showDraftReview) return@LaunchedEffect
        isLoading = true
        val loaded = withContext(Dispatchers.IO) {
            val dir = repository.workspaceProjectDir(workId)
            if (dir == null) {
                Triple("", null as List<WorkspaceSectionTree.Node>?, 0)
            } else {
                val count = NovelDraftBranchStore.listBranches(dir).sumOf { branch ->
                    branch.entries.count { it.status != NovelDraftBranchStore.ReviewStatus.MERGED }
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
                        // 拍平成可见行：只有展开的目录才把孩子放进来。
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

    var text by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var isLoading by remember { mutableStateOf(true) }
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
