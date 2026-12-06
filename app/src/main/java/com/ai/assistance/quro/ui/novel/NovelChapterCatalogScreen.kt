package com.ai.assistance.quro.ui.novel

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.ai.assistance.quro.R
import com.ai.assistance.quro.core.novel.NovelRepository
import com.ai.assistance.quro.core.novel.NovelVolume
import com.ai.assistance.quro.core.novel.NovelWork
import com.ai.assistance.quro.ui.settings.SettingsRow
import com.ai.assistance.quro.ui.settings.SettingsScaffold
import com.ai.assistance.quro.ui.settings.SettingsSection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 小说工作台第二级：作品 → 卷 → 章节目录。
 *
 * - 章节按卷分组（[NovelWork.chaptersOfVolume]），显示四态徽标与字数；
 * - 空态分三层：作品不存在 / 作品没有卷 / 某卷还没有章节；
 * - 新建卷、章节都走 [NovelRepository] 现有写接口，成功后回读索引，不做本地假数据。
 */
@Composable
fun NovelChapterCatalogScreen(
    workId: String,
    onBack: () -> Unit,
    onOpenChapter: (String) -> Unit,
) {
    val context = LocalContext.current
    val repository = remember(context) { NovelRepository.fromContext(context) }
    val scope = rememberCoroutineScope()

    var work by remember { mutableStateOf<NovelWork?>(null) }
    var isLoading by remember { mutableStateOf(true) }
    var showAddVolume by remember { mutableStateOf(false) }
    var addChapterToVolume by remember { mutableStateOf<NovelVolume?>(null) }
    var isCreating by remember { mutableStateOf(false) }
    var createError by remember { mutableStateOf<String?>(null) }

    suspend fun loadWork(showLoading: Boolean) {
        if (showLoading) isLoading = true
        work = withContext(Dispatchers.IO) {
            repository.loadWorks().firstOrNull { it.id == workId }
        }
        if (showLoading) isLoading = false
    }

    LaunchedEffect(workId) { loadWork(showLoading = true) }

    val volumes = remember(work) {
        work?.volumes?.sortedWith(compareBy({ it.order }, { it.createdAt })).orEmpty()
    }

    SettingsScaffold(
        title = work?.title?.ifBlank { workId } ?: stringResource(R.string.novel_chapters_title),
        onBack = onBack,
        actions = {
            if (work != null) {
                IconButton(onClick = {
                    createError = null
                    showAddVolume = true
                }) {
                    Icon(
                        Icons.Default.Add,
                        contentDescription = stringResource(R.string.novel_chapters_add_volume),
                    )
                }
            }
        },
    ) {
        when {
            isLoading -> NovelLoadingState(label = stringResource(R.string.novel_workspace_loading))
            work == null -> NovelEmptyState(
                title = stringResource(R.string.novel_chapters_not_found_title),
                body = stringResource(R.string.novel_chapters_not_found_body),
            )
            volumes.isEmpty() -> NovelEmptyState(
                title = stringResource(R.string.novel_chapters_empty_title),
                body = stringResource(R.string.novel_chapters_empty_body),
                actionLabel = stringResource(R.string.novel_chapters_add_volume),
                onAction = { showAddVolume = true },
            )
            else -> volumes.forEach { volume ->
                VolumeSection(
                    volume = volume,
                    chapters = work?.chaptersOfVolume(volume.id).orEmpty(),
                    onOpenChapter = onOpenChapter,
                    onAddChapter = {
                        createError = null
                        addChapterToVolume = volume
                    },
                )
            }
        }
    }

    val creatingVolume = addChapterToVolume == null
    if (showAddVolume || addChapterToVolume != null) {
        NovelTextInputDialog(
            title = stringResource(
                if (creatingVolume) R.string.novel_chapters_add_volume
                else R.string.novel_chapters_add_chapter,
            ),
            label = stringResource(
                if (creatingVolume) R.string.novel_chapters_volume_hint
                else R.string.novel_chapters_chapter_hint,
            ),
            confirmLabel = stringResource(R.string.novel_workspace_create),
            cancelLabel = stringResource(R.string.novel_workspace_cancel),
            confirmEnabled = !isCreating,
            errorMessage = createError,
            onDismiss = {
                showAddVolume = false
                addChapterToVolume = null
                createError = null
            },
            onConfirm = { title ->
                if (title.isNotBlank() && !isCreating) {
                    val volume = addChapterToVolume
                    isCreating = true
                    createError = null
                    scope.launch {
                        try {
                            if (volume == null) {
                                withContext(Dispatchers.IO) { repository.createVolume(workId, title) }
                                showAddVolume = false
                                loadWork(showLoading = false)
                            } else {
                                val chapter = withContext(Dispatchers.IO) {
                                    repository.createChapter(workId, volume.id, title)
                                }
                                addChapterToVolume = null
                                onOpenChapter(chapter.id)
                            }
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
}

@Composable
private fun VolumeSection(
    volume: NovelVolume,
    chapters: List<com.ai.assistance.quro.core.novel.NovelChapter>,
    onOpenChapter: (String) -> Unit,
    onAddChapter: () -> Unit,
) {
    val totalWords = remember(chapters) { chapters.sumOf { it.wordCount } }
    SettingsSection(
        header = volume.title,
        footer = stringResource(R.string.novel_chapters_volume_footer, chapters.size, totalWords),
    ) {
        if (chapters.isEmpty()) {
            SettingsRow(
                title = stringResource(R.string.novel_chapters_no_chapters),
                subtitle = stringResource(R.string.novel_chapters_no_chapters_hint),
                onClick = onAddChapter,
                showDivider = false,
            )
        } else {
            chapters.forEachIndexed { index, chapter ->
                val statusColor = novelChapterStatusColor(chapter.status)
                SettingsRow(
                    title = chapter.title.ifBlank { chapter.id },
                    subtitle = stringResource(R.string.novel_chapters_word_count, chapter.wordCount),
                    onClick = { onOpenChapter(chapter.id) },
                    showDivider = index != chapters.lastIndex,
                    trailing = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .background(statusColor, CircleShape),
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = novelChapterStatusLabel(chapter.status),
                                style = MaterialTheme.typography.labelSmall,
                                color = statusColor,
                            )
                        }
                    },
                )
            }
            SettingsRow(
                title = stringResource(R.string.novel_chapters_add_chapter),
                onClick = onAddChapter,
                showChevron = false,
                showDivider = false,
            )
        }
    }
}
