package com.ai.assistance.quro.ui.novel

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Book
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.RateReview
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ai.assistance.quro.R
import com.ai.assistance.quro.core.novel.NovelDraftBranchStore
import com.ai.assistance.quro.core.novel.NovelRepository
import com.ai.assistance.quro.core.novel.NovelWork
import com.ai.assistance.quro.core.novel.WorkspaceSectionTree
import com.ai.assistance.quro.ui.settings.SettingsScaffold
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * [T-codex-host-mobile-ui] Level 1 & Level 2 of the sidebar "Projects" entry.
 *
 * - Level 1 ([NovelProjectsScreen]): book-name list reading directly from [NovelRepository]
 *   (no second database, no file copying, no chat box).
 * - Level 2 ([NovelProjectTreeScreen]): expandable/collapsible real workspace directory tree
 *   backed by [WorkspaceSectionTree.build], preserving strict per-book isolation, clear
 *   draft/draft-branch vs. formal manuscript distinction, and direct handoff to
 *   [NovelDraftReviewScreen] (author-approved merge) and existing Chapter Editor / Bookshelf.
 */
enum class ProjectNodeRole {
    DRAFT_BRANCH,
    DRAFT,
    FORMAL_MANUSCRIPT,
    READ_ONLY,
    NORMAL,
}

enum class ProjectNodeAction {
    OPEN_DRAFT_REVIEW,
    OPEN_CHAPTERS,
    TOGGLE_DIR,
    OPEN_FILE,
    NONE,
}

data class FlattenedTreeRow(
    val node: WorkspaceSectionTree.Node,
    val depth: Int,
    val role: ProjectNodeRole,
    val isExpanded: Boolean,
)

object ProjectWorkspaceTreeModel {

    private val draftKeywords = listOf("草稿", "draft")

    fun classifyRole(node: WorkspaceSectionTree.Node): ProjectNodeRole {
        val rel = node.relativePath.lowercase()
        val name = node.name.lowercase()
        val branchDir = NovelDraftBranchStore.DRAFT_BRANCH_DIR.lowercase()
        return when {
            rel == branchDir || rel.startsWith("$branchDir/") || name == branchDir ->
                ProjectNodeRole.DRAFT_BRANCH
            node.isTextDir ->
                ProjectNodeRole.FORMAL_MANUSCRIPT
            draftKeywords.any { name.contains(it) || rel.contains("/$it") || rel.startsWith(it) } ->
                ProjectNodeRole.DRAFT
            node.readOnly ->
                ProjectNodeRole.READ_ONLY
            else ->
                ProjectNodeRole.NORMAL
        }
    }

    fun resolveRowAction(row: FlattenedTreeRow): ProjectNodeAction {
        val node = row.node
        return when {
            row.role == ProjectNodeRole.DRAFT_BRANCH && node.isDirectory ->
                ProjectNodeAction.OPEN_DRAFT_REVIEW
            node.isTextDir && node.isDirectory ->
                ProjectNodeAction.OPEN_CHAPTERS
            node.isDirectory ->
                ProjectNodeAction.TOGGLE_DIR
            node.viewable ->
                ProjectNodeAction.OPEN_FILE
            else ->
                ProjectNodeAction.NONE
        }
    }

    /**
     * Flattens [roots] according to [expandedPaths] while strictly respecting each node's
     * real workspace hierarchy.
     */
    fun flatten(
        roots: List<WorkspaceSectionTree.Node>,
        expandedPaths: Set<String>,
    ): List<FlattenedTreeRow> {
        val result = mutableListOf<FlattenedTreeRow>()
        fun walk(nodes: List<WorkspaceSectionTree.Node>, depth: Int) {
            for (node in nodes) {
                val role = classifyRole(node)
                val expandable = node.isDirectory &&
                    !node.isTextDir &&
                    role != ProjectNodeRole.DRAFT_BRANCH
                val expanded = expandable && node.relativePath in expandedPaths
                result += FlattenedTreeRow(
                    node = node,
                    depth = depth,
                    role = role,
                    isExpanded = expanded,
                )
                if (expanded && node.children.isNotEmpty()) {
                    walk(node.children, depth + 1)
                }
            }
        }
        walk(roots, 0)
        return result
    }

    /**
     * Toggles expansion of [relativePath] inside [expandedPaths].
     */
    fun togglePath(expandedPaths: Set<String>, relativePath: String): Set<String> =
        if (relativePath in expandedPaths) expandedPaths - relativePath else expandedPaths + relativePath

    /**
     * Default expanded top-level directories when entering a book's workspace tree.
     * Expands real browsable folders (e.g. outline / prompt / draft dirs) on entry,
     * skipping read-only dirs and the formal-manuscript pointer directory.
     */
    fun defaultExpandedPaths(roots: List<WorkspaceSectionTree.Node>): Set<String> =
        roots.filter { it.isDirectory && !it.readOnly && !it.isTextDir }
            .take(3)
            .map { it.relativePath }
            .toSet()
}

private data class ProjectSummaryItem(
    val work: NovelWork,
    val workspaceDir: File?,
    val pendingDraftCount: Int,
)

@Composable
fun NovelProjectsScreen(
    onBack: () -> Unit,
    onOpenProjectTree: (String) -> Unit,
    onOpenBookshelf: () -> Unit,
    onOpenMountSettings: () -> Unit,
) {
    val context = LocalContext.current
    val repository = remember(context) { NovelRepository.fromContext(context) }
    var filter by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf<String?>(null) }
    var items by remember { mutableStateOf<List<ProjectSummaryItem>>(emptyList()) }
    var isLoading by remember { mutableStateOf(true) }

    LaunchedEffect(Unit) {
        isLoading = true
        items = withContext(Dispatchers.IO) {
            val works = (repository.loadWorks() + repository.workspaceWorks())
                .distinctBy { it.id }
                .sortedByDescending { it.updatedAt }
            works.map { work ->
                val dir = repository.workspaceProjectDir(work.id)
                val pending = if (dir != null) {
                    runCatching {
                        NovelDraftBranchStore.listBranches(dir).sumOf { branch ->
                            branch.entries.count { it.status != NovelDraftBranchStore.ReviewStatus.MERGED }
                        }
                    }.getOrDefault(0)
                } else {
                    0
                }
                ProjectSummaryItem(work = work, workspaceDir = dir, pendingDraftCount = pending)
            }
        }
        isLoading = false
    }

    val scheme = MaterialTheme.colorScheme
    SettingsScaffold(
        title = stringResource(R.string.projects_title),
        onBack = onBack,
        scrollable = false,
        actions = {
            if (items.isNotEmpty() && filter == null) SearchAction { filter = "" }
            TextButton(onClick = onOpenBookshelf) {
                Text(stringResource(R.string.projects_open_bookshelf))
            }
        },
    ) {
        when {
            isLoading -> {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(modifier = Modifier.size(28.dp), strokeWidth = 2.5.dp)
                }
            }
            items.isEmpty() -> {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 24.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Folder,
                        contentDescription = null,
                        modifier = Modifier.size(40.dp),
                        tint = scheme.onSurfaceVariant.copy(alpha = 0.7f),
                    )
                    Spacer(Modifier.height(12.dp))
                    Text(
                        text = stringResource(R.string.projects_empty_title),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = scheme.onSurface,
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = stringResource(R.string.projects_empty_desc),
                        style = MaterialTheme.typography.bodyMedium,
                        color = scheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(16.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedButton(onClick = onOpenMountSettings) {
                            Text(stringResource(R.string.projects_mount_workspace))
                        }
                        OutlinedButton(onClick = onOpenBookshelf) {
                            Text(stringResource(R.string.projects_open_bookshelf))
                        }
                    }
                }
            }
            else -> {
              val query = filter.orEmpty()
              val visible = remember(items, query) { items.filter { matchesTitle(it.work.title, query) } }
              Column(Modifier.fillMaxSize()) {
                filter?.let { CatalogFilter(it) { value -> filter = value } }
                LazyColumn(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    item(key = "header_subtitle") {
                        Text(
                            text = stringResource(R.string.projects_subtitle),
                            style = MaterialTheme.typography.bodySmall,
                            color = scheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 8.dp, bottom = 2.dp, start = 4.dp),
                        )
                    }
                    if (visible.isEmpty()) item { Text(stringResource(R.string.search_no_results, query)) }
                    items(visible, key = { it.work.id }) { item ->
                        ProjectBookCard(
                            item = item,
                            onClick = { onOpenProjectTree(item.work.id) },
                        )
                    }
                    item(key = "bottom_spacer") {
                        Spacer(Modifier.height(20.dp))
                    }
                  }
                }
            }
        }
    }
}

@Composable
private fun ProjectBookCard(
    item: ProjectSummaryItem,
    onClick: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(16.dp)
    Surface(
        shape = shape,
        color = scheme.surfaceContainerLow,
        border = BorderStroke(0.5.dp, scheme.outlineVariant.copy(alpha = 0.55f)),
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(scheme.primary.copy(alpha = 0.12f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Outlined.Folder,
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                    tint = scheme.primary,
                )
            }
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = item.work.title,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = scheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(3.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    val pathHint = item.workspaceDir?.name
                        ?: stringResource(R.string.projects_tree_no_workspace_title)
                    Text(
                        text = pathHint,
                        fontSize = 12.sp,
                        color = scheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (item.pendingDraftCount > 0) {
                        ProjectRoleBadge(
                            text = stringResource(
                                R.string.projects_tree_pending_drafts_badge,
                                item.pendingDraftCount,
                            ),
                            isHighlight = true,
                        )
                    }
                }
            }
            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = scheme.onSurfaceVariant.copy(alpha = 0.7f),
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

@Composable
fun NovelProjectTreeScreen(
    workId: String,
    onBack: () -> Unit,
    onOpenChapters: () -> Unit,
    onOpenFile: (String) -> Unit,
    onOpenBookshelf: () -> Unit,
    onOpenMountSettings: () -> Unit,
) {
    val context = LocalContext.current
    val repository = remember(context) { NovelRepository.fromContext(context) }

    // Key all per-book state on workId so switching books never leaks previous book's tree.
    var bookTitle by remember(workId) { mutableStateOf("") }
    var roots by remember(workId) { mutableStateOf<List<WorkspaceSectionTree.Node>?>(null) }
    var expandedPaths by remember(workId) { mutableStateOf<Set<String>>(emptySet()) }
    var pendingDraftCount by remember(workId) { mutableStateOf(0) }
    var isLoading by remember(workId) { mutableStateOf(true) }
    var showDraftReview by remember(workId) { mutableStateOf(false) }

    LaunchedEffect(workId, showDraftReview) {
        if (showDraftReview) return@LaunchedEffect
        isLoading = true
        val loaded = withContext(Dispatchers.IO) {
            val allWorks = repository.loadWorks() + repository.workspaceWorks()
            val workTitle = allWorks.firstOrNull { it.id == workId }?.title.orEmpty()
            val dir = repository.workspaceProjectDir(workId)
            if (dir == null) {
                Triple(workTitle, null as List<WorkspaceSectionTree.Node>?, 0)
            } else {
                val tree = WorkspaceSectionTree.build(dir)
                val pending = runCatching {
                    NovelDraftBranchStore.listBranches(dir).sumOf { branch ->
                        branch.entries.count { it.status != NovelDraftBranchStore.ReviewStatus.MERGED }
                    }
                }.getOrDefault(0)
                Triple(workTitle.ifEmpty { dir.name }, tree, pending)
            }
        }
        bookTitle = loaded.first
        roots = loaded.second
        pendingDraftCount = loaded.third
        if (expandedPaths.isEmpty() && loaded.second != null) {
            expandedPaths = ProjectWorkspaceTreeModel.defaultExpandedPaths(loaded.second!!)
        }
        isLoading = false
    }

    if (showDraftReview) {
        NovelDraftReviewScreen(
            workId = workId,
            onBack = { showDraftReview = false },
        )
        return
    }

    val scheme = MaterialTheme.colorScheme
    SettingsScaffold(
        title = bookTitle.ifEmpty { stringResource(R.string.projects_tree_title) },
        onBack = onBack,
        scrollable = false,
        actions = {
            TextButton(onClick = onOpenChapters) {
                Text(stringResource(R.string.projects_tree_open_chapters))
            }
        },
    ) {
        when {
            isLoading -> {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(modifier = Modifier.size(28.dp), strokeWidth = 2.5.dp)
                }
            }
            roots == null -> {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 24.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Book,
                        contentDescription = null,
                        modifier = Modifier.size(38.dp),
                        tint = scheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(12.dp))
                    Text(
                        text = stringResource(R.string.projects_tree_no_workspace_title),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = scheme.onSurface,
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = stringResource(R.string.projects_tree_no_workspace_desc),
                        style = MaterialTheme.typography.bodyMedium,
                        color = scheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(16.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedButton(onClick = onOpenChapters) {
                            Text(stringResource(R.string.projects_tree_open_chapters))
                        }
                        OutlinedButton(onClick = onOpenMountSettings) {
                            Text(stringResource(R.string.projects_mount_workspace))
                        }
                    }
                }
            }
            else -> {
                val flatRows = remember(roots, expandedPaths) {
                    ProjectWorkspaceTreeModel.flatten(roots.orEmpty(), expandedPaths)
                }
                Column(modifier = Modifier.fillMaxSize()) {
                    // Codex Host FilesBody-style quick action bar (no chat box).
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = if (pendingDraftCount > 0) {
                                scheme.primary.copy(alpha = 0.12f)
                            } else {
                                scheme.surfaceContainerLow
                            },
                            border = BorderStroke(0.5.dp, scheme.outlineVariant.copy(alpha = 0.55f)),
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .clickable { showDraftReview = true },
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.RateReview,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                    tint = if (pendingDraftCount > 0) scheme.primary else scheme.onSurfaceVariant,
                                )
                                Text(
                                    text = if (pendingDraftCount > 0) {
                                        stringResource(R.string.projects_tree_pending_drafts_badge, pendingDraftCount)
                                    } else {
                                        stringResource(R.string.projects_tree_open_drafts)
                                    },
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = if (pendingDraftCount > 0) scheme.primary else scheme.onSurface,
                                )
                            }
                        }
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = scheme.surfaceContainerLow,
                            border = BorderStroke(0.5.dp, scheme.outlineVariant.copy(alpha = 0.55f)),
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .clickable(onClick = onOpenBookshelf),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Book,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                    tint = scheme.onSurfaceVariant,
                                )
                                Text(
                                    text = stringResource(R.string.projects_tree_bookshelf_shortcut),
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = scheme.onSurface,
                                )
                            }
                        }
                    }

                    if (flatRows.isEmpty()) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(24.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = stringResource(R.string.projects_tree_empty_dir),
                                color = scheme.onSurfaceVariant,
                            )
                        }
                    } else {
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = scheme.surfaceContainerLow,
                            border = BorderStroke(0.5.dp, scheme.outlineVariant.copy(alpha = 0.55f)),
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f)
                                .padding(horizontal = 16.dp, vertical = 4.dp),
                        ) {
                            LazyColumn(modifier = Modifier.fillMaxSize()) {
                                items(flatRows, key = { it.node.relativePath }) { row ->
                                    WorkspaceTreeRow(
                                        row = row,
                                        onToggleDir = {
                                            expandedPaths = ProjectWorkspaceTreeModel.togglePath(
                                                expandedPaths,
                                                row.node.relativePath,
                                            )
                                        },
                                        onOpenChapters = onOpenChapters,
                                        onOpenDraftReview = { showDraftReview = true },
                                        onOpenFile = { onOpenFile(row.node.relativePath) },
                                    )
                                }
                            }
                        }
                        Spacer(Modifier.height(12.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun WorkspaceTreeRow(
    row: FlattenedTreeRow,
    onToggleDir: () -> Unit,
    onOpenChapters: () -> Unit,
    onOpenDraftReview: () -> Unit,
    onOpenFile: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val node = row.node
    val indent = (12 + row.depth * 18).dp
    val action = ProjectWorkspaceTreeModel.resolveRowAction(row)

    val rowClickModifier = if (action != ProjectNodeAction.NONE) {
        Modifier.clickable {
            when (action) {
                ProjectNodeAction.OPEN_DRAFT_REVIEW -> onOpenDraftReview()
                ProjectNodeAction.OPEN_CHAPTERS -> onOpenChapters()
                ProjectNodeAction.TOGGLE_DIR -> onToggleDir()
                ProjectNodeAction.OPEN_FILE -> onOpenFile()
                ProjectNodeAction.NONE -> Unit
            }
        }
    } else {
        Modifier
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(rowClickModifier)
            .padding(start = indent, end = 12.dp, top = 11.dp, bottom = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (node.isDirectory) {
            val isToggleableDir = action == ProjectNodeAction.TOGGLE_DIR
            Icon(
                imageVector = if (isToggleableDir && row.isExpanded) {
                    Icons.Outlined.KeyboardArrowDown
                } else {
                    Icons.AutoMirrored.Filled.KeyboardArrowRight
                },
                contentDescription = if (isToggleableDir) {
                    stringResource(
                        if (row.isExpanded) R.string.projects_tree_collapse else R.string.projects_tree_expand,
                    )
                } else {
                    null
                },
                modifier = Modifier.size(18.dp),
                tint = scheme.onSurfaceVariant,
            )
            Spacer(Modifier.width(4.dp))
            Icon(
                imageVector = if (isToggleableDir && row.isExpanded) Icons.Outlined.FolderOpen else Icons.Outlined.Folder,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
                tint = when (row.role) {
                    ProjectNodeRole.DRAFT_BRANCH, ProjectNodeRole.DRAFT -> scheme.tertiary
                    ProjectNodeRole.FORMAL_MANUSCRIPT -> scheme.primary
                    else -> scheme.onSurfaceVariant
                },
            )
        } else {
            Spacer(Modifier.width(22.dp))
            Icon(
                imageVector = Icons.Outlined.Description,
                contentDescription = null,
                modifier = Modifier.size(17.dp),
                tint = if (action == ProjectNodeAction.NONE) {
                    scheme.onSurfaceVariant.copy(alpha = 0.55f)
                } else {
                    scheme.onSurfaceVariant
                },
            )
        }

        Spacer(Modifier.width(10.dp))

        Text(
            text = node.name,
            fontSize = 14.sp,
            fontWeight = if (node.isDirectory) FontWeight.Medium else FontWeight.Normal,
            color = if (action == ProjectNodeAction.NONE) {
                scheme.onSurfaceVariant.copy(alpha = 0.65f)
            } else {
                scheme.onSurface
            },
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )

        Spacer(Modifier.width(8.dp))

        when (row.role) {
            ProjectNodeRole.DRAFT_BRANCH -> ProjectRoleBadge(
                text = stringResource(R.string.projects_tree_draft_branch_badge),
                isHighlight = true,
            )
            ProjectNodeRole.DRAFT -> ProjectRoleBadge(
                text = stringResource(R.string.projects_tree_draft_badge),
                isHighlight = true,
            )
            ProjectNodeRole.FORMAL_MANUSCRIPT -> {
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = scheme.primary.copy(alpha = 0.12f),
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .clickable(onClick = onOpenChapters),
                ) {
                    Text(
                        text = stringResource(R.string.projects_tree_formal_badge),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        color = scheme.primary,
                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                    )
                }
            }
            ProjectNodeRole.READ_ONLY -> ProjectRoleBadge(
                text = stringResource(R.string.projects_tree_readonly_badge),
                isHighlight = false,
            )
            ProjectNodeRole.NORMAL -> Unit
        }
    }
}

@Composable
private fun ProjectRoleBadge(
    text: String,
    isHighlight: Boolean,
) {
    val scheme = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = if (isHighlight) {
            scheme.tertiaryContainer.copy(alpha = 0.85f)
        } else {
            scheme.surfaceVariant.copy(alpha = 0.7f)
        },
    ) {
        Text(
            text = text,
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium,
            color = if (isHighlight) scheme.onTertiaryContainer else scheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
        )
    }
}
