package com.ai.assistance.quro.ui.novel

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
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
import androidx.compose.ui.Alignment
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.ai.assistance.quro.R
import com.ai.assistance.quro.core.novel.NovelChapter
import com.ai.assistance.quro.core.novel.NovelChapterStatus
import com.ai.assistance.quro.core.novel.NovelRepository
import com.ai.assistance.quro.core.novel.NovelVolume
import com.ai.assistance.quro.core.novel.NovelWork
import com.ai.assistance.quro.ui.settings.SettingsRow
import com.ai.assistance.quro.ui.settings.SettingsScaffold
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 小说工作台第二级：作品 → 卷 → 章节目录。
 *
 * - 章节按卷分组（[NovelWork.chaptersOfVolume]），状态徽标可点改（[NovelStatusChip]）；
 * - 章节行尾「⋯」＝重命名 / 上移 / 下移 / 移到其他卷 / 删除；
 * - 卷的操作挂在每卷卡片末行（新建章节那一行）的「⋯」＝重命名 / 上移 / 下移 / 删除；
 * - 所有写操作都走 [NovelRepository] 现有接口，成功后回读索引，不做本地假数据。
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

    // 行操作目标（重命名 / 删除各一个入口，同一时刻只会开一个对话框）
    var renameChapter by remember { mutableStateOf<NovelChapter?>(null) }
    var deleteChapter by remember { mutableStateOf<NovelChapter?>(null) }
    var renameVolume by remember { mutableStateOf<NovelVolume?>(null) }
    var deleteVolume by remember { mutableStateOf<NovelVolume?>(null) }
    var isActing by remember { mutableStateOf(false) }
    var actionError by remember { mutableStateOf<String?>(null) }

    suspend fun loadWork(showLoading: Boolean) {
        if (showLoading) isLoading = true
        work = withContext(Dispatchers.IO) {
            // [T-novel-workspace-truth] 工作区的书也要能打开，否则从作品页点进来就是「找不到」
            repository.findWorkAny(workId)
        }
        if (showLoading) isLoading = false
    }

    LaunchedEffect(workId) { loadWork(showLoading = true) }

    var filter by androidx.compose.runtime.saveable.rememberSaveable(workId) { mutableStateOf<String?>(null) }
    val volumes = remember(work) {
        work?.volumes?.sortedWith(compareBy({ it.order }, { it.createdAt })).orEmpty()
    }

    /** 一次行操作：写库 → 回读索引；失败原样显示，不静默。 */
    fun runAction(op: suspend () -> Unit) {
        if (isActing) return
        isActing = true
        actionError = null
        scope.launch {
            try {
                op()
                loadWork(showLoading = false)
            } catch (e: Exception) {
                actionError = e.message ?: e.toString()
            } finally {
                isActing = false
            }
        }
    }

    fun moveChapter(volume: NovelVolume, chapter: NovelChapter, delta: Int) {
        val ordered = work?.chaptersOfVolume(volume.id)?.map { it.id }.orEmpty()
        val from = ordered.indexOf(chapter.id)
        val to = from + delta
        if (from < 0 || to < 0 || to >= ordered.size) return
        // [T-novel-chapter-reorder] 工作区的书：顺序就是文件名里的序号，跟相邻那章互换序号。
        if (repository.isWorkspaceWork(workId)) {
            val neighbor = ordered[to]
            runAction { withContext(Dispatchers.IO) { repository.swapWorkspaceChapters(workId, chapter.id, neighbor) } }
            return
        }
        val next = ordered.toMutableList().also { it.add(to, it.removeAt(from)) }
        runAction { withContext(Dispatchers.IO) { repository.reorderChapters(workId, volume.id, next) } }
    }

    fun moveVolume(volume: NovelVolume, delta: Int) {
        val ordered = volumes.map { it.id }
        val from = ordered.indexOf(volume.id)
        val to = from + delta
        if (from < 0 || to < 0 || to >= ordered.size) return
        val next = ordered.toMutableList().also { it.add(to, it.removeAt(from)) }
        runAction { withContext(Dispatchers.IO) { repository.reorderVolumes(workId, next) } }
    }

    fun applyStatus(chapter: NovelChapter, status: NovelChapterStatus) {
        runAction { withContext(Dispatchers.IO) { repository.setChapterStatus(workId, chapter.id, status) } }
    }

    // [T-novel-xuanzhi-fix] 书名改成页内的大号墨迹标题（第一批本该用在书名上），顶栏就不再重复写一遍。
    val showHeroTitle = !isLoading && work != null
    SettingsScaffold(
        title = if (showHeroTitle) "" else work?.title?.ifBlank { workId } ?: stringResource(R.string.novel_chapters_title),
        onBack = onBack,
        actions = {
            if (work != null && filter == null) SearchAction { filter = "" }
            // [T-novel-ui-polish] 工作区的书只有一个卷（就是正文目录），新建卷会报「作品不存在」，不给入口。
            if (work != null && !repository.isWorkspaceWork(workId)) {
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
        val query = filter
        if (query != null) {
            CatalogFilter(query) { filter = it }
            // Keep original order and hide mutation controls while filtering.
            val matches = remember(work, query) {
                volumes.flatMap { volume -> work?.chaptersOfVolume(volume.id).orEmpty() }
                    .filter { matchesTitle(it.title.ifBlank { it.id }, query) }
            }
            if (matches.isEmpty()) {
                androidx.compose.material3.Text(stringResource(R.string.search_no_results, query))
            }
            matches.forEach { chapter ->
                androidx.compose.material3.TextButton(
                    onClick = { onOpenChapter(chapter.id) },
                    modifier = Modifier.fillMaxWidth(),
                ) { androidx.compose.material3.Text(chapter.title.ifBlank { chapter.id }) }
            }
            return@SettingsScaffold
        }
        val heroWork = work
        if (showHeroTitle && heroWork != null) {
            NovelSerifTitle(
                text = heroWork.title.ifBlank { workId },
                size = NovelType.title1,
                color = NovelTextPrimary,
                literary = heroWork.serifFont,
                modifier = Modifier.padding(horizontal = NovelRhythm.screenHorizontalPadding, vertical = 4.dp),
            )
            // [T-novel-bookshelf] 书名下面：全书统计 +「接着写」最近改过的那一章
            val lastEdited = remember(heroWork) { heroWork.chapters.maxByOrNull { it.updatedAt } }
            NovelCatalogHeader(
                summary = stringResource(
                    R.string.novel_workspace_work_subtitle,
                    heroWork.volumes.size,
                    heroWork.chapters.size,
                    heroWork.totalWordCount(),
                ),
                continueLabel = lastEdited?.let {
                    stringResource(R.string.novel_catalog_continue, it.title.ifBlank { it.id })
                },
                onContinue = { lastEdited?.let { onOpenChapter(it.id) } },
            )
        }
        when {
            // [T-novel-bookshelf] 目录骨架屏（没有书封，只有字条），数据到了不跳版
            isLoading -> NovelSkeletonList(rows = 4, cover = false)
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
            else -> volumes.forEachIndexed { volumeIndex, volume ->
              // [T-novel-xuanzhi-2] 第二批 ②：目录像卷轴纵向铺开，一卷接一卷往下展（等第一批「展卷」放大落定再开始）。
              // [T-novel-ui-polish-2] 每次进入工作台每卷只展一次，从编辑页返回目录页不重播；新建的卷仍会展一次。
              val playUnroll = remember(workId, volume.id) {
                  NovelScrollUnrollSeen.consumePlay("catalog:$workId:${volume.id}")
              }
              NovelScrollUnroll(
                  delayMillis = 160 + volumeIndex.coerceAtMost(4) * 140,
                  durationMillis = 620,
                  play = playUnroll,
              ) {
                VolumeSection(
                    volume = volume,
                    volumeIndex = volumeIndex,
                    volumeCount = volumes.size,
                    otherVolumes = volumes.filterNot { it.id == volume.id },
                    chapters = work?.chaptersOfVolume(volume.id).orEmpty(),
                    // [T-novel-literary-font] 作品级开关：这本书开了，目录页的卷标题才换文艺字体
                    literary = work?.serifFont == true,
                    // [T-novel-workspace-truth] 工作区的书写入还没接，先收掉入口
                    workspace = workId.startsWith(NovelRepository.WORKSPACE_ID_PREFIX),
                    onOpenChapter = onOpenChapter,
                    onAddChapter = {
                        createError = null
                        addChapterToVolume = volume
                    },
                    onRenameVolume = {
                        actionError = null
                        renameVolume = volume
                    },
                    onMoveVolume = { delta -> moveVolume(volume, delta) },
                    onDeleteVolume = {
                        actionError = null
                        deleteVolume = volume
                    },
                    onRenameChapter = { chapter ->
                        actionError = null
                        renameChapter = chapter
                    },
                    onMoveChapter = { chapter, delta -> moveChapter(volume, chapter, delta) },
                    onMoveChapterTo = { chapter, target ->
                        runAction {
                            withContext(Dispatchers.IO) {
                                repository.moveChapterToVolume(workId, chapter.id, target.id)
                            }
                        }
                    },
                    onSetStatus = { chapter, status -> applyStatus(chapter, status) },
                    onDeleteChapter = { chapter ->
                        actionError = null
                        deleteChapter = chapter
                    },
                )
              }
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
                                    // [T-novel-workspace-truth] 工作区的书新建章节直接落 正文/
                                    // （映射时是合成卷，volume.id 对它没有意义）
                                    if (repository.isWorkspaceWork(workId)) {
                                        repository.createWorkspaceChapter(workId, title)
                                    } else {
                                        repository.createChapter(workId, volume.id, title)
                                    }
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

    val chapterToRename = renameChapter
    if (chapterToRename != null) {
        NovelTextInputDialog(
            title = stringResource(R.string.novel_action_rename_chapter),
            label = stringResource(R.string.novel_chapters_chapter_hint),
            initialValue = chapterToRename.title,
            confirmLabel = stringResource(R.string.novel_action_save),
            cancelLabel = stringResource(R.string.novel_workspace_cancel),
            confirmEnabled = !isActing,
            errorMessage = actionError,
            onDismiss = {
                renameChapter = null
                actionError = null
            },
            onConfirm = { title ->
                if (title.isNotBlank()) {
                    runAction {
                        withContext(Dispatchers.IO) {
                            if (repository.isWorkspaceWork(workId)) {
                                repository.renameWorkspaceChapter(workId, chapterToRename.id, title)
                            } else {
                                repository.updateChapterTitle(workId, chapterToRename.id, title)
                            }
                        }
                        renameChapter = null
                    }
                }
            },
        )
    }

    val chapterToDelete = deleteChapter
    if (chapterToDelete != null) {
        NovelConfirmDialog(
            title = stringResource(R.string.novel_action_delete_chapter),
            body = stringResource(
                R.string.novel_confirm_delete_chapter,
                chapterToDelete.title.ifBlank { chapterToDelete.id },
                chapterToDelete.wordCount,
            ),
            confirmLabel = stringResource(R.string.novel_action_delete),
            cancelLabel = stringResource(R.string.novel_workspace_cancel),
            confirmEnabled = !isActing,
            errorMessage = actionError,
            onDismiss = {
                deleteChapter = null
                actionError = null
            },
            onConfirm = {
                runAction {
                    withContext(Dispatchers.IO) {
                        // 工作区的书：删=移到 草稿/删除备份/，永不物理删除
                        if (repository.isWorkspaceWork(workId)) {
                            repository.deleteWorkspaceChapter(workId, chapterToDelete.id)
                        } else {
                            repository.deleteChapter(workId, chapterToDelete.id)
                        }
                    }
                    deleteChapter = null
                }
            },
        )
    }

    val volumeToRename = renameVolume
    if (volumeToRename != null) {
        NovelTextInputDialog(
            title = stringResource(R.string.novel_action_rename_volume),
            label = stringResource(R.string.novel_chapters_volume_hint),
            initialValue = volumeToRename.title,
            confirmLabel = stringResource(R.string.novel_action_save),
            cancelLabel = stringResource(R.string.novel_workspace_cancel),
            confirmEnabled = !isActing,
            errorMessage = actionError,
            onDismiss = {
                renameVolume = null
                actionError = null
            },
            onConfirm = { title ->
                if (title.isNotBlank()) {
                    runAction {
                        withContext(Dispatchers.IO) {
                            repository.updateVolumeTitle(workId, volumeToRename.id, title)
                        }
                        renameVolume = null
                    }
                }
            },
        )
    }

    val volumeToDelete = deleteVolume
    if (volumeToDelete != null) {
        val doomedCount = work?.chapters?.count { it.volumeId == volumeToDelete.id } ?: 0
        NovelConfirmDialog(
            title = stringResource(R.string.novel_action_delete_volume),
            body = stringResource(
                R.string.novel_confirm_delete_volume,
                volumeToDelete.title.ifBlank { volumeToDelete.id },
                doomedCount,
            ),
            confirmLabel = stringResource(R.string.novel_action_delete),
            cancelLabel = stringResource(R.string.novel_workspace_cancel),
            confirmEnabled = !isActing,
            errorMessage = actionError,
            onDismiss = {
                deleteVolume = null
                actionError = null
            },
            onConfirm = {
                runAction {
                    withContext(Dispatchers.IO) { repository.deleteVolume(workId, volumeToDelete.id) }
                    deleteVolume = null
                }
            },
        )
    }
}

@Composable
private fun VolumeSection(
    volume: NovelVolume,
    volumeIndex: Int,
    volumeCount: Int,
    otherVolumes: List<NovelVolume>,
    chapters: List<NovelChapter>,
    // [T-novel-literary-font] 本书是否启用文艺字体（作品级，默认关）
    literary: Boolean,
    /**
     * [T-novel-workspace-truth] 工作区来的书。
     *
     * 章节能写（新建/改名/删除都落工作区那个 txt，走 WorkspaceNovelWriter 的守卫），
     * 但**卷与状态不能**：工作区里没有卷实体（映射时合成一卷），也没有状态字段——
     * 这两个是软件侧的写作流程元数据，硬写进文件名会破坏用户可读性。
     * 所以只把这两类入口收掉，而不是整页只读。
     */
    workspace: Boolean,
    onOpenChapter: (String) -> Unit,
    onAddChapter: () -> Unit,
    onRenameVolume: () -> Unit,
    onMoveVolume: (Int) -> Unit,
    onDeleteVolume: () -> Unit,
    onRenameChapter: (NovelChapter) -> Unit,
    onMoveChapter: (NovelChapter, Int) -> Unit,
    onMoveChapterTo: (NovelChapter, NovelVolume) -> Unit,
    onSetStatus: (NovelChapter, NovelChapterStatus) -> Unit,
    onDeleteChapter: (NovelChapter) -> Unit,
) {
    val totalWords = remember(chapters) { chapters.sumOf { it.wordCount } }
    val volumeMenuLabel = stringResource(R.string.novel_action_more_volume, volume.title)
    // [T-novel-glass] 与作品页同一种玻璃卡：目录页/编辑器是同一个写作流程，面上不能两套
    NovelGlassSection(
        header = volume.title,
        footer = if (workspace) {
            stringResource(R.string.novel_chapters_workspace_hint, chapters.size, totalWords)
        } else {
            stringResource(R.string.novel_chapters_volume_footer, chapters.size, totalWords)
        },
        literary = literary,
    ) {
        chapters.forEachIndexed { index, chapter ->
            // 菜单项在这里拼好：Compose 插件不接受在 buildList 的构造器里调 stringResource
            val chapterEntries = mutableListOf(
                NovelActionEntry(
                    label = stringResource(R.string.novel_action_rename),
                    onClick = { onRenameChapter(chapter) },
                ),
            )
            // [T-novel-chapter-reorder] 工作区的书顺序由文件名里的序号决定：上移 / 下移 = 跟相邻那章互换序号。
            // 移到别的卷仍只给软件里的书（工作区的书只有一个卷）。
            run {
                chapterEntries.add(
                    NovelActionEntry(
                        label = stringResource(R.string.novel_action_move_up),
                        enabled = index > 0,
                        onClick = { onMoveChapter(chapter, -1) },
                    ),
                )
                chapterEntries.add(
                    NovelActionEntry(
                        label = stringResource(R.string.novel_action_move_down),
                        enabled = index != chapters.lastIndex,
                        onClick = { onMoveChapter(chapter, 1) },
                    ),
                )
            }
            if (!workspace) otherVolumes.forEach { target ->
                chapterEntries.add(
                    NovelActionEntry(
                        label = stringResource(R.string.novel_action_move_to, target.title),
                        onClick = { onMoveChapterTo(chapter, target) },
                    ),
                )
            }
            chapterEntries.add(
                NovelActionEntry(
                    label = stringResource(R.string.novel_action_delete),
                    destructive = true,
                    onClick = { onDeleteChapter(chapter) },
                ),
            )
            // [T-novel-polish] 第三批：章节行换成带序号的稿纸行，副标题加「上次动笔」。
            val wordsLabel = stringResource(R.string.novel_chapters_word_count, chapter.wordCount)
            val editedLabel = if (chapter.wordCount > 0) novelRelativeTime(chapter.updatedAt) else null
            NovelChapterRow(
                ordinal = index + 1,
                title = chapter.title.ifBlank { chapter.id },
                subtitle = if (editedLabel != null) "$wordsLabel · $editedLabel" else wordsLabel,
                onClick = { onOpenChapter(chapter.id) },
                showDivider = index != chapters.lastIndex,
                literary = literary,
                trailing = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        // [T-novel-workspace-truth] 状态是软件侧的流程元数据，
                        // 工作区文件里没有这个信息，所以不给（给了就是骗人）
                        if (!workspace) {
                            NovelStatusChip(
                                status = chapter.status,
                                menuDescription = stringResource(
                                    R.string.novel_action_set_status,
                                    chapter.title.ifBlank { chapter.id },
                                ),
                                onSelect = { onSetStatus(chapter, it) },
                            )
                            Spacer(Modifier.width(2.dp))
                        }
                        // [T-novel-ui-polish] ⋯ 菜单以前也包在 !workspace 里，工作区的书（现在新建的都是）
                        // 章节改名/删除明明接好了却没有入口。状态徽标仍只给私有索引的书。
                        NovelActionsMenu(
                            entries = chapterEntries,
                            contentDescription = stringResource(R.string.novel_action_more),
                        )
                    }
                },
            )
        }
        // 卷级操作挂在卡片末行：分组卡片的标题行没有可挂的尾部插槽，
        // 而末行本来就是这一卷的收尾行（新建章节 / 空卷提示）。
        val lastRowMenu: @Composable () -> Unit = {
            // 注意别写成 return@Composable：这个 lambda 的隐式标签是变量名 lastRowMenu，
            // @Composable 是注解不是标签，写上去编译不过。
            if (!workspace) {
            NovelActionsMenu(
                entries = listOf(
                    NovelActionEntry(
                        label = stringResource(R.string.novel_action_rename),
                        onClick = onRenameVolume,
                    ),
                    NovelActionEntry(
                        label = stringResource(R.string.novel_action_move_up),
                        enabled = volumeIndex > 0,
                        onClick = { onMoveVolume(-1) },
                    ),
                    NovelActionEntry(
                        label = stringResource(R.string.novel_action_move_down),
                        enabled = volumeIndex != volumeCount - 1,
                        onClick = { onMoveVolume(1) },
                    ),
                    NovelActionEntry(
                        label = stringResource(R.string.novel_action_delete),
                        destructive = true,
                        onClick = onDeleteVolume,
                    ),
                ),
                contentDescription = volumeMenuLabel,
            )
            }
        }
        if (chapters.isEmpty()) {
            SettingsRow(
                title = stringResource(R.string.novel_chapters_no_chapters),
                subtitle = stringResource(R.string.novel_chapters_no_chapters_hint),
                onClick = onAddChapter,
                showDivider = false,
                showChevron = false,
                trailing = lastRowMenu,
            )
        } else {
            SettingsRow(
                title = stringResource(R.string.novel_chapters_add_chapter),
                onClick = onAddChapter,
                showChevron = false,
                showDivider = false,
                trailing = lastRowMenu,
            )
        }
    }
}
