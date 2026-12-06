package com.ai.assistance.quro.ui.novel

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.ai.assistance.quro.R
import com.ai.assistance.quro.core.novel.NovelRepository
import com.ai.assistance.quro.core.novel.NovelWork
import com.ai.assistance.quro.ui.settings.SettingsRow
import com.ai.assistance.quro.ui.settings.SettingsScaffold
import com.ai.assistance.quro.ui.settings.SettingsSection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 小说工作台第一级：作品列表。
 *
 * 数据只读 `core/novel` 的 [NovelRepository]，不新建第二套存储。
 * 空态给出「新建作品」直达；加载态用 [NovelLoadingState]；写入失败原样显示错误。
 * 每行尾部「⋯」＝重命名 / 删除（删除级联卷与章节正文，必须确认）。
 */
@Composable
fun NovelWorksScreen(
    onBack: () -> Unit,
    onOpenWork: (String) -> Unit,
) {
    val context = LocalContext.current
    val repository = remember(context) { NovelRepository.fromContext(context) }
    val scope = rememberCoroutineScope()
    val defaultVolumeTitle = stringResource(R.string.novel_workspace_default_volume)

    var works by remember { mutableStateOf<List<NovelWork>>(emptyList()) }
    var isLoading by remember { mutableStateOf(true) }
    var showCreate by remember { mutableStateOf(false) }
    var isCreating by remember { mutableStateOf(false) }
    var createError by remember { mutableStateOf<String?>(null) }
    // 行操作：重命名 / 删除的目标作品（同一时刻只可能有一个）
    var renameTarget by remember { mutableStateOf<NovelWork?>(null) }
    var deleteTarget by remember { mutableStateOf<NovelWork?>(null) }
    var isActing by remember { mutableStateOf(false) }
    var actionError by remember { mutableStateOf<String?>(null) }

    suspend fun loadWorks(showLoading: Boolean) {
        if (showLoading) isLoading = true
        works = withContext(Dispatchers.IO) { repository.loadWorks() }
        if (showLoading) isLoading = false
    }

    LaunchedEffect(Unit) { loadWorks(showLoading = true) }

    SettingsScaffold(
        title = stringResource(R.string.novel_workspace_title),
        onBack = onBack,
        actions = {
            IconButton(onClick = {
                createError = null
                showCreate = true
            }) {
                Icon(
                    Icons.Default.Add,
                    contentDescription = stringResource(R.string.novel_workspace_create_work),
                )
            }
        },
    ) {
        when {
            isLoading -> NovelLoadingState(label = stringResource(R.string.novel_workspace_loading))
            works.isEmpty() -> NovelEmptyState(
                title = stringResource(R.string.novel_workspace_empty_title),
                body = stringResource(R.string.novel_workspace_empty_body),
                actionLabel = stringResource(R.string.novel_workspace_create_work),
                onAction = { showCreate = true },
            )
            else -> SettingsSection(
                header = stringResource(R.string.novel_workspace_section_works),
                footer = stringResource(R.string.novel_workspace_section_works_footer),
            ) {
                works.forEachIndexed { index, work ->
                    SettingsRow(
                        title = work.title.ifBlank { work.id },
                        subtitle = stringResource(
                            R.string.novel_workspace_work_subtitle,
                            work.volumes.size,
                            work.chapters.size,
                            work.totalWordCount(),
                        ),
                        onClick = { onOpenWork(work.id) },
                        showDivider = index != works.lastIndex,
                        trailing = {
                            NovelActionsMenu(
                                entries = listOf(
                                    NovelActionEntry(
                                        label = stringResource(R.string.novel_action_rename),
                                        onClick = {
                                            actionError = null
                                            renameTarget = work
                                        },
                                    ),
                                    NovelActionEntry(
                                        label = stringResource(R.string.novel_action_delete),
                                        destructive = true,
                                        onClick = {
                                            actionError = null
                                            deleteTarget = work
                                        },
                                    ),
                                ),
                                contentDescription = stringResource(R.string.novel_action_more),
                            )
                        },
                    )
                }
            }
        }
    }

    if (showCreate) {
        NovelTextInputDialog(
            title = stringResource(R.string.novel_workspace_create_work),
            label = stringResource(R.string.novel_workspace_work_title_hint),
            confirmLabel = stringResource(R.string.novel_workspace_create),
            cancelLabel = stringResource(R.string.novel_workspace_cancel),
            confirmEnabled = !isCreating,
            errorMessage = createError,
            onDismiss = {
                showCreate = false
                createError = null
            },
            onConfirm = { title ->
                if (title.isNotBlank() && !isCreating) {
                    isCreating = true
                    createError = null
                    scope.launch {
                        try {
                            withContext(Dispatchers.IO) {
                                repository.createWork(title, "", defaultVolumeTitle)
                            }
                            showCreate = false
                            loadWorks(showLoading = false)
                        } catch (e: Exception) {
                            createError = e.message ?: e.toString()
                        } finally {
                            isCreating = false
                        }
                    }
                }
            },
        )
    }

    val renaming = renameTarget
    if (renaming != null) {
        NovelTextInputDialog(
            title = stringResource(R.string.novel_action_rename_work),
            label = stringResource(R.string.novel_workspace_work_title_hint),
            initialValue = renaming.title,
            confirmLabel = stringResource(R.string.novel_action_save),
            cancelLabel = stringResource(R.string.novel_workspace_cancel),
            confirmEnabled = !isActing,
            errorMessage = actionError,
            onDismiss = {
                renameTarget = null
                actionError = null
            },
            onConfirm = { title ->
                if (title.isNotBlank() && !isActing) {
                    isActing = true
                    scope.launch {
                        try {
                            withContext(Dispatchers.IO) {
                                repository.updateWork(renaming.id, title = title)
                            }
                            renameTarget = null
                            actionError = null
                            loadWorks(showLoading = false)
                        } catch (e: Exception) {
                            actionError = e.message ?: e.toString()
                        } finally {
                            isActing = false
                        }
                    }
                }
            },
        )
    }

    val doomed = deleteTarget
    if (doomed != null) {
        NovelConfirmDialog(
            title = stringResource(R.string.novel_action_delete_work),
            body = stringResource(
                R.string.novel_confirm_delete_work,
                doomed.title.ifBlank { doomed.id },
                doomed.volumes.size,
                doomed.chapters.size,
            ),
            confirmLabel = stringResource(R.string.novel_action_delete),
            cancelLabel = stringResource(R.string.novel_workspace_cancel),
            confirmEnabled = !isActing,
            errorMessage = actionError,
            onDismiss = {
                deleteTarget = null
                actionError = null
            },
            onConfirm = {
                isActing = true
                scope.launch {
                    try {
                        // deleteWork 返回 false 只代表「已经不在」，视为删除完成，回读索引即可
                        withContext(Dispatchers.IO) { repository.deleteWork(doomed.id) }
                        deleteTarget = null
                        actionError = null
                        loadWorks(showLoading = false)
                    } catch (e: Exception) {
                        actionError = e.message ?: e.toString()
                    } finally {
                        isActing = false
                    }
                }
            },
        )
    }
}
