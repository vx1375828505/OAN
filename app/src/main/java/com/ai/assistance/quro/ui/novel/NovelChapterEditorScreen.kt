package com.ai.assistance.quro.ui.novel

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import kotlin.math.roundToInt
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.runtime.derivedStateOf
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.foundation.clickable
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.Lifecycle
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.material3.OutlinedTextField
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ai.assistance.quro.R
import com.ai.assistance.quro.core.novel.ChapterVersions
import com.ai.assistance.quro.core.novel.NovelChapter
import com.ai.assistance.quro.core.novel.NovelChapterStatus
import com.ai.assistance.quro.core.novel.NovelRepository
import com.ai.assistance.quro.core.novel.NovelTextFind
import com.ai.assistance.quro.core.novel.countWords
import com.ai.assistance.quro.ui.settings.SettingsScaffold
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class NovelSaveState {
    SAVED,
    UNSAVED,
    SAVING,
    FAILED,
}

/**
 * 小说正文阅读 / 编辑页。
 *
 * - 正文仍落 `filesDir/novel/chapters/{workId}/{chapterId}.md`（[NovelRepository]），
 *   不另建编辑器存储；
 * - 实时字数用 [countWords]（与元数据同一口径）；
 * - 字号 / 行距只存 SharedPreferences，属于阅读偏好，不进小说数据层；
 * - 停笔 1.2s 自动保存，保存状态（未保存 / 保存中 / 已保存 / 保存失败）常驻底栏；
 * - 返回前强制保存，保存成功才退出，失败留在页面明示。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NovelChapterEditorScreen(
    workId: String,
    chapterId: String,
    onBack: () -> Unit,
    /** [T-novel-session-binding] 跳到该作品绑定的聊天会话；未绑定时不可用。 */
    onOpenSession: (String) -> Unit = {},
    /** [T-novel-editor-adjacent] 上一篇 / 下一篇：按卷序、章序取相邻章节。 */
    onOpenChapter: (String) -> Unit = {},
) {
    val context = LocalContext.current
    val repository = remember(context) { NovelRepository.fromContext(context) }
    val scope = rememberCoroutineScope()

    val prefs = remember(context) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }
    var fontSizeSp by remember { mutableStateOf(prefs.getFloat(KEY_FONT_SIZE, DEFAULT_FONT_SIZE)) }
    var lineSpacing by remember { mutableStateOf(prefs.getFloat(KEY_LINE_SPACING, DEFAULT_LINE_SPACING)) }

    var chapter by remember { mutableStateOf<NovelChapter?>(null) }
    var content by remember { mutableStateOf("") }
    var isDirty by remember { mutableStateOf(false) }
    var isLoading by remember { mutableStateOf(true) }
    var saveState by remember { mutableStateOf(NovelSaveState.SAVED) }
    var showDisplaySheet by remember { mutableStateOf(false) }
    // 元数据操作（改名 / 改状态）与正文保存分开：失败各说各的，不互相掩盖
    var showRename by remember { mutableStateOf(false) }
    var isRenaming by remember { mutableStateOf(false) }
    var renameError by remember { mutableStateOf<String?>(null) }
    var metaError by remember { mutableStateOf<String?>(null) }
    // [T-novel-session-binding] 作品绑定的会话 id（未绑定为 null），随章节一起读出来
    var boundSessionId by remember { mutableStateOf<String?>(null) }
    // [T-novel-editor-adjacent] 全书顺序里的相邻章节 id（null = 到头）
    var prevChapterId by remember { mutableStateOf<String?>(null) }
    var nextChapterId by remember { mutableStateOf<String?>(null) }
    // [T-novel-undo] 磁盘上应有的正文（读入/保存后更新），用来发现「编辑页开着时别处改过这章」；
    // 每次打开后的第一次保存先存一份旧版，所以用户自己的改动也能撤回。
    var diskBaseline by remember { mutableStateOf<String?>(null) }
    var firstSaveDone by remember { mutableStateOf(false) }
    var showVersions by remember { mutableStateOf(false) }
    var versions by remember { mutableStateOf<List<ChapterVersions.Version>>(emptyList()) }
    var pendingRestore by remember { mutableStateOf<ChapterVersions.Version?>(null) }
    var versionError by remember { mutableStateOf<String?>(null) }
    // [T-novel-undo] 保存时发现这章刚被别处（多半是 AI）改过：那一版已存进历史版本，弹一句告诉用户。
    var showExternalChange by remember { mutableStateOf(false) }
    // [T-novel-ui-polish-2] 返回时保存失败：弹确认框允许「不保存直接退」，避免文件夹异常时退不出编辑页。
    var showDiscardOnSaveFailure by remember { mutableStateOf(false) }
    // [T-novel-xuanzhi] 手动保存成功盖一次「存」字印章；自动保存不盖，免得打字时一直闪。
    val notifyWriter = LocalNotice.current
    var sealTick by remember { mutableStateOf(0) }
    // [T-novel-polish] 第二批：本次打开时的字数，底栏显示「本次 +N」，给写作者一点进度感。
    var sessionStartWords by remember { mutableStateOf<Int?>(null) }
    var wordCount by remember { mutableStateOf(0) }
    val haptic = LocalHapticFeedback.current
    // [T-novel-find-replace] 本章查找替换：highlightQuery 非空时在正文里把匹配处涂上底色。
    var showFind by remember { mutableStateOf(false) }
    var findQuery by remember { mutableStateOf("") }
    var replacement by remember { mutableStateOf("") }
    var highlightQuery by remember { mutableStateOf("") }
    var findMessage by remember { mutableStateOf<String?>(null) }
    var isReplacing by remember { mutableStateOf(false) }
    // [T-novel-xuanzhi-fix] 这本书开没开文艺字体（章名标题跟着换衬线族）
    var serifBook by remember { mutableStateOf(false) }
    // [T-novel-focus] 专注写作：顶栏、底栏、章末翻章、进度细线全收起，只剩正文；
    // 状态栏也藏起来（从屏幕边缘下滑可临时看）。返回键或右上角淡色「退出专注」恢复。
    var focusMode by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    // [T-novel-xuanzhi-2] 第二批 ⑥：是不是从「上一篇 / 下一篇」翻过来的（+1 下一篇，-1 上一篇，0 不翻）。
    val pageTurn = remember { NovelPageTurn.consume() }
    // 工作区的书：改名走文件名，章节状态是私有索引的账（工作区文件里没有），不显示。
    val isWorkspaceBook = remember(workId) { repository.isWorkspaceWork(workId) }

    LaunchedEffect(workId, chapterId) {
        isLoading = true
        val loaded = withContext(Dispatchers.IO) {
            // [T-novel-workspace-truth] 同上：正文读取已在仓库里认 ws- 前缀，这里只负责找到书
            val work = repository.findWorkAny(workId)
            val found = work?.chapters?.firstOrNull { it.id == chapterId }
            // 阅读顺序由仓库统一给出（目录页与这里共用一份，避免两处排序错位）
            val ordered = work?.let { repository.orderedChapterIds(it) }.orEmpty()
            val index = ordered.indexOf(chapterId)
            Data(
                chapter = found,
                content = if (found == null) "" else repository.readChapterContent(workId, chapterId),
                sessionId = work?.sessionId,
                prevId = if (index > 0) ordered[index - 1] else null,
                nextId = if (index >= 0 && index < ordered.lastIndex) ordered[index + 1] else null,
                serif = work?.serifFont == true,
            )
        }
        val startWords = withContext(Dispatchers.Default) { countWords(loaded.content) }
        sessionStartWords = startWords
        wordCount = startWords
        chapter = loaded.chapter
        content = loaded.content
        diskBaseline = loaded.content
        firstSaveDone = false
        boundSessionId = loaded.sessionId
        prevChapterId = loaded.prevId
        nextChapterId = loaded.nextId
        serifBook = loaded.serif
        isDirty = false
        saveState = NovelSaveState.SAVED
        isLoading = false
    }

    suspend fun persist(force: Boolean): Boolean {
        if (!force && !isDirty) return true
        // [T-novel-workspace-truth] 工作区的书现在能存了：
        // repository.writeChapterContent 认 ws- 前缀，直接写工作区那个 txt（tmp+rename，不截断原稿）。
        val snapshot = content
        saveState = NovelSaveState.SAVING
        return try {
            val updated = withContext(Dispatchers.IO) {
                repository.writeChapterContent(
                    workId, chapterId, snapshot,
                    expectedOnDisk = diskBaseline,
                    snapshotReason = if (firstSaveDone) null else ChapterVersions.REASON_EDITOR,
                    onExternalChange = { showExternalChange = true },
                )
            }
            diskBaseline = snapshot
            firstSaveDone = true
            chapter = updated
            if (content == snapshot) {
                isDirty = false
                saveState = NovelSaveState.SAVED
            } else {
                // 保存期间又输入了新内容：不能把新内容误标成已保存。
                saveState = NovelSaveState.UNSAVED
            }
            true
        } catch (_: Exception) {
            saveState = NovelSaveState.FAILED
            false
        }
    }

    /** 手动改章节状态：数据层允许任意方向流转（正文与字数不受影响）。 */
    fun applyStatus(status: NovelChapterStatus) {
        scope.launch {
            try {
                chapter = withContext(Dispatchers.IO) {
                    repository.setChapterStatus(workId, chapterId, status)
                }
                metaError = null
            } catch (e: Exception) {
                metaError = e.message ?: e.toString()
            }
        }
    }

    /** 改章节标题：只动元数据，正在输入的正文留在本页，不会被回读覆盖。 */
    fun applyRename(title: String) {
        if (title.isBlank() || isRenaming) return
        isRenaming = true
        scope.launch {
            try {
                chapter = withContext(Dispatchers.IO) {
                    // [T-novel-ui-polish] 工作区的书改名要改文件名；以前一律走私有索引，报「作品不存在」。
                    if (isWorkspaceBook) {
                        repository.renameWorkspaceChapter(workId, chapterId, title)
                    } else {
                        repository.updateChapterTitle(workId, chapterId, title)
                    }
                }
                showRename = false
                renameError = null
                metaError = null
            } catch (e: Exception) {
                renameError = e.message ?: e.toString()
            } finally {
                isRenaming = false
            }
        }
    }

    // 停笔 1.2s 自动保存；保存成功会清 isDirty，effect 随之退出。
    LaunchedEffect(content, isDirty) {
        if (!isDirty) return@LaunchedEffect
        delay(AUTO_SAVE_DELAY_MS)
        persist(force = false)
    }

    // [T-novel-editor-flush] 退到后台（Home / 切走 / 锁屏）先落盘。
    // 只靠防抖窗口会漏掉「打到一半直接切走」——那时 1.2s 还没到，进程却可能再也回不来。
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP && isDirty) {
                scope.launch { persist(force = true) }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val saveAndBack: () -> Unit = {
        scope.launch {
            if (persist(force = false)) {
                onBack()
            } else {
                showDiscardOnSaveFailure = true
            }
        }
    }
    BackHandler(enabled = !isLoading && chapter != null) { saveAndBack() }
    // [T-novel-focus] 后注册的先生效：专注时返回键只退出专注，不离开编辑页。
    BackHandler(enabled = focusMode) { focusMode = false }
    FocusSystemBars(hidden = focusMode)

    // [T-novel-editor-perf] 字数是 O(n)：20 万字的章节如果每次按键都在主线程重算，
    // 打字就会卡。改成防抖 + 后台计算，代价只是底栏数字晚 300ms 更新。
    LaunchedEffect(content) {
        delay(WORD_COUNT_DEBOUNCE_MS)
        wordCount = withContext(Dispatchers.Default) { countWords(content) }
    }

    // [T-novel-polish] 翻章：菜单和正文末尾的「上一章 / 下一章」共用。先落盘再走，存不上就留在本页。
    fun turnTo(target: String, direction: Int) {
        scope.launch {
            if (persist(force = false)) {
                haptic.performHapticFeedback(HapticFeedbackType.ContextClick)
                NovelPageTurn.mark(direction)
                onOpenChapter(target)
            } else {
                haptic.performHapticFeedback(HapticFeedbackType.Reject)
            }
        }
    }

    // [T-novel-polish] 正文滚动状态提到外面：顶上那条细线显示读到/写到全章的哪儿。
    val textScroll = rememberScrollState()

    // [T-novel-xuanzhi-2] 整页（连顶栏）绕书脊翻过来；不是换章进来时原样显示，没有额外开销。
    NovelPageTurnIn(direction = pageTurn, modifier = Modifier.fillMaxSize()) {
    SettingsScaffold(
        title = chapter?.title.orEmpty(),
        onBack = saveAndBack,
        topBarVisible = !focusMode,
        actions = {
            // [T-novel-focus] 一键进入专注写作。
            IconButton(
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.ContextClick)
                    focusMode = true
                },
                enabled = !isLoading && chapter != null,
            ) {
                Icon(
                    Icons.Default.Fullscreen,
                    contentDescription = stringResource(R.string.novel_focus_enter),
                )
            }
            IconButton(
                onClick = {
                    renameError = null
                    showRename = true
                },
                enabled = !isLoading && chapter != null,
            ) {
                Icon(
                    Icons.Default.Edit,
                    contentDescription = stringResource(R.string.novel_action_rename_chapter),
                )
            }
            NovelActionsMenu(
                entries = buildList {
                    val sessionId = boundSessionId
                    if (sessionId != null) {
                        add(
                            NovelActionEntry(
                                label = stringResource(R.string.novel_session_open_chapter),
                                onClick = { onOpenSession(sessionId) },
                            ),
                        )
                    }
                    // [T-novel-undo] 历史版本：AI 覆盖前、手动编辑前、润色前存下的旧版都在这里。
                    add(
                        NovelActionEntry(
                            label = stringResource(R.string.novel_versions_title),
                            onClick = {
                                versionError = null
                                scope.launch {
                                    versions = withContext(Dispatchers.IO) {
                                        runCatching { repository.chapterVersions(workId, chapterId) }.getOrDefault(emptyList())
                                    }
                                    showVersions = true
                                }
                            },
                        ),
                    )
                    add(
                        NovelActionEntry(
                            label = stringResource(R.string.novel_find_title),
                            onClick = {
                                findMessage = null
                                if (findQuery.isEmpty()) findQuery = highlightQuery
                                showFind = true
                            },
                        ),
                    )
                    if (highlightQuery.isNotEmpty()) {
                        add(
                            NovelActionEntry(
                                label = stringResource(R.string.novel_find_clear),
                                onClick = { highlightQuery = "" },
                            ),
                        )
                    }
                    val prev = prevChapterId
                    add(
                        NovelActionEntry(
                            label = stringResource(R.string.novel_editor_prev_chapter),
                            enabled = prev != null,
                            onClick = {
                                // [T-novel-ui-polish] 翻章前先落盘：以前直接跳走，停笔不到 1.2 秒的字会丢。
                                prev?.let { turnTo(it, -1) }
                            },
                        ),
                    )
                    val next = nextChapterId
                    add(
                        NovelActionEntry(
                            label = stringResource(R.string.novel_editor_next_chapter),
                            enabled = next != null,
                            onClick = {
                                // [T-novel-ui-polish] 翻章前先落盘：以前直接跳走，停笔不到 1.2 秒的字会丢。
                                next?.let { turnTo(it, 1) }
                            },
                        ),
                    )
                },
                contentDescription = stringResource(R.string.novel_action_more),
            )
            TextButton(
                onClick = {
                    scope.launch {
                        if (persist(force = true)) {
                            if (!isDirty && saveState == NovelSaveState.SAVED) {
                                sealTick++
                                notifyWriter(context.getString(R.string.novel_editor_saved))
                            }
                            haptic.performHapticFeedback(HapticFeedbackType.Confirm)
                        } else {
                            notifyWriter(context.getString(R.string.novel_editor_save_failed))
                            haptic.performHapticFeedback(HapticFeedbackType.Reject)
                        }
                    }
                },
                enabled = !isLoading && chapter != null && saveState != NovelSaveState.SAVING,
            ) {
                Text(stringResource(R.string.novel_editor_save))
            }
        },
        scrollable = false,
        bottomBar = {
            val current = chapter
            androidx.compose.animation.AnimatedVisibility(
                visible = current != null && !focusMode,
                enter = androidx.compose.animation.expandVertically() + fadeIn(),
                exit = androidx.compose.animation.shrinkVertically() + fadeOut(),
            ) {
                if (current != null) EditorStatusBar(
                    chapter = current,
                    saveState = saveState,
                    wordCount = wordCount,
                    sessionDelta = sessionStartWords?.let { wordCount - it } ?: 0,
                    metaError = metaError,
                    sealTick = sealTick,
                    showStatus = !isWorkspaceBook,
                    onSetStatus = { applyStatus(it) },
                    onOpenDisplay = { showDisplaySheet = true },
                )
            }
        },
    ) {
        when {
            // [T-novel-polish] 第三批：打开章节时显示稿纸骨架，不再是居中转圈。
            isLoading -> NovelPaperSkeleton(Modifier.fillMaxSize())
            chapter == null -> NovelEmptyState(
                title = stringResource(R.string.novel_editor_not_found_title),
                body = stringResource(R.string.novel_editor_not_found_body),
            )
            else -> Box(Modifier.fillMaxSize()) {
            BasicTextField(
                value = content,
                onValueChange = {
                    content = it
                    isDirty = true
                },
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(textScroll)
                    .padding(
                        horizontal = NovelRhythm.screenHorizontalPadding,
                        vertical = NovelRhythm.firstSectionTopGap,
                    ),
                textStyle = MaterialTheme.typography.bodyLarge.copy(
                    fontSize = fontSizeSp.sp,
                    lineHeight = (fontSizeSp * lineSpacing).sp,
                    color = NovelTextPrimary,
                ),
                cursorBrush = SolidColor(NovelAccent),
                visualTransformation = run {
                    val mark = NovelAccent.copy(alpha = 0.28f)
                    remember(highlightQuery, mark) { findHighlight(highlightQuery, mark) }
                },
                decorationBox = { inner ->
                    // [T-novel-xuanzhi-fix] 第一批「墨迹浮现标题」本该用在章名上，之前只用在空白页：
                    // 稿纸顶上加章名，逐字墨迹晕开（改名后重播一次）。放在装饰层里，跟正文一起滚，
                    // 输入框仍铺满整页，点哪儿都能落笔。
                    Column {
                        chapter?.title?.takeIf { it.isNotBlank() }?.let { heading ->
                            NovelSerifTitle(
                                text = heading,
                                size = NovelType.title2,
                                color = NovelTextPrimary,
                                literary = serifBook,
                                modifier = Modifier.padding(bottom = NovelRhythm.sectionTopGapDense),
                            )
                        }
                    Box {
                        if (content.isEmpty()) {
                            Text(
                                text = stringResource(R.string.novel_editor_placeholder),
                                style = MaterialTheme.typography.bodyLarge.copy(
                                    fontSize = fontSizeSp.sp,
                                    lineHeight = (fontSizeSp * lineSpacing).sp,
                                ),
                                color = NovelTextTertiary,
                            )
                        }
                        inner()
                    }
                    if (!focusMode) {
                        ChapterEndNav(
                            hasPrev = prevChapterId != null,
                            hasNext = nextChapterId != null,
                            onPrev = { prevChapterId?.let { turnTo(it, -1) } },
                            onNext = { nextChapterId?.let { turnTo(it, 1) } },
                        )
                    }
                    }
                },
            )
            if (!focusMode) {
                NovelScrollProgressLine(
                    scroll = textScroll,
                    modifier = Modifier.align(Alignment.TopStart),
                )
            }
            // [T-novel-focus] 专注时唯一留着的控件：右上角一枚很淡的「退出专注」。
            androidx.compose.animation.AnimatedVisibility(
                visible = focusMode,
                enter = fadeIn(tween(400)),
                exit = fadeOut(tween(200)),
                modifier = Modifier.align(Alignment.TopEnd),
            ) {
                FocusExitChip(onClick = { focusMode = false })
            }
            }
        }
    }
    }

    if (showDisplaySheet) {
        ModalBottomSheet(onDismissRequest = { showDisplaySheet = false }) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = NovelRhythm.screenHorizontalPadding)
                    .padding(bottom = NovelRhythm.sectionTopGap),
            ) {
                Text(
                    text = stringResource(R.string.novel_editor_display),
                    style = MaterialTheme.typography.titleMedium,
                    color = NovelTextPrimary,
                )
                Spacer(Modifier.height(NovelRhythm.headerToCardGap))
                // [T-novel-polish] 第四批：拖滑块时直接看到正文效果（取本章开头一小段，空章用占位句）。
                val previewText = content.trim().take(DISPLAY_PREVIEW_CHARS)
                    .ifEmpty { stringResource(R.string.novel_editor_placeholder) }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(MaterialTheme.colorScheme.surfaceContainerLowest)
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                ) {
                    Text(
                        text = previewText,
                        style = MaterialTheme.typography.bodyLarge.copy(
                            fontSize = fontSizeSp.sp,
                            lineHeight = (fontSizeSp * lineSpacing).sp,
                        ),
                        color = NovelTextPrimary,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(Modifier.height(NovelRhythm.sectionTopGap))
                Text(
                    text = stringResource(
                        R.string.novel_editor_font_size_value,
                        fontSizeSp.toInt(),
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = NovelTextSecondary,
                )
                Slider(
                    value = fontSizeSp,
                    onValueChange = {
                        // [T-novel-polish] 第四批：字号按整数一档一档走，每跳一档轻点一下。
                        if (it.toInt() != fontSizeSp.toInt()) {
                            haptic.performHapticFeedback(HapticFeedbackType.SegmentTick)
                        }
                        fontSizeSp = it
                        prefs.edit().putFloat(KEY_FONT_SIZE, it).apply()
                    },
                    valueRange = MIN_FONT_SIZE..MAX_FONT_SIZE,
                    steps = (MAX_FONT_SIZE - MIN_FONT_SIZE).toInt() - 1,
                )
                Spacer(Modifier.height(NovelRhythm.headerToCardGap))
                Text(
                    text = stringResource(
                        R.string.novel_editor_line_spacing_value,
                        lineSpacing,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = NovelTextSecondary,
                )
                Slider(
                    value = lineSpacing,
                    onValueChange = {
                        // [T-novel-polish] 第四批：行距按 0.1 一档，跳档轻点一下。
                        if (kotlin.math.abs(it - lineSpacing) > 0.001f) {
                            haptic.performHapticFeedback(HapticFeedbackType.SegmentTick)
                        }
                        lineSpacing = it
                        prefs.edit().putFloat(KEY_LINE_SPACING, it).apply()
                    },
                    valueRange = MIN_LINE_SPACING..MAX_LINE_SPACING,
                    steps = ((MAX_LINE_SPACING - MIN_LINE_SPACING) * 10f).roundToInt() - 1,
                )
                Spacer(Modifier.height(NovelRhythm.headerToCardGap))
                TextButton(
                    onClick = { showDisplaySheet = false },
                    modifier = Modifier.align(Alignment.End),
                ) {
                    Text(stringResource(R.string.novel_editor_done))
                }
            }
        }
    }

    if (showFind) {
        val hits = remember(content, findQuery) { NovelTextFind.count(content, findQuery) }
        AlertDialog(
            onDismissRequest = { if (!isReplacing) showFind = false },
            title = { Text(stringResource(R.string.novel_find_title)) },
            text = {
                Column {
                    OutlinedTextField(
                        value = findQuery,
                        onValueChange = {
                            findQuery = it
                            findMessage = null
                        },
                        label = { Text(stringResource(R.string.novel_find_query)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = replacement,
                        onValueChange = { replacement = it },
                        label = { Text(stringResource(R.string.novel_find_replacement)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(8.dp))
                    val status = findMessage ?: when {
                        findQuery.isEmpty() -> null
                        hits == 0 -> stringResource(R.string.novel_find_none)
                        else -> stringResource(R.string.novel_find_count, hits)
                    }
                    if (status != null) {
                        Text(status, style = MaterialTheme.typography.bodySmall, color = NovelTextSecondary)
                    }
                }
            },
            confirmButton = {
                Row {
                    TextButton(
                        onClick = {
                            highlightQuery = findQuery
                            showFind = false
                        },
                        enabled = hits > 0 && !isReplacing,
                    ) { Text(stringResource(R.string.novel_find_mark)) }
                    TextButton(
                        onClick = {
                            val query = findQuery
                            val newText = replacement
                            isReplacing = true
                            scope.launch {
                                try {
                                    // 先把正在打的字存下；再让下一次保存先存一份旧版，替换后能从「历史版本」退回。
                                    if (!persist(force = false)) {
                                        findMessage = context.getString(R.string.novel_versions_restore_save_first)
                                        return@launch
                                    }
                                    val (replaced, n) = NovelTextFind.replaceAll(content, query, newText)
                                    if (n == 0) return@launch
                                    content = replaced
                                    isDirty = true
                                    firstSaveDone = false
                                    persist(force = true)
                                    highlightQuery = newText
                                    findMessage = context.getString(R.string.novel_find_replaced, n)
                                } finally {
                                    isReplacing = false
                                }
                            }
                        },
                        enabled = hits > 0 && !isReplacing && findQuery != replacement,
                    ) { Text(stringResource(R.string.novel_find_replace_all)) }
                }
            },
            dismissButton = {
                TextButton(onClick = { showFind = false }, enabled = !isReplacing) {
                    Text(stringResource(R.string.novel_editor_done))
                }
            },
        )
    }

    if (showVersions) {
        ChapterVersionsDialog(
            versions = versions,
            errorMessage = versionError,
            onPick = { pendingRestore = it },
            onDismiss = { showVersions = false },
        )
    }

    if (showExternalChange) {
        AlertDialog(
            onDismissRequest = { showExternalChange = false },
            title = { Text(stringResource(R.string.novel_external_change_title)) },
            text = { Text(stringResource(R.string.novel_external_change_body)) },
            confirmButton = {
                TextButton(onClick = {
                    showExternalChange = false
                    versionError = null
                    scope.launch {
                        versions = withContext(Dispatchers.IO) {
                            runCatching { repository.chapterVersions(workId, chapterId) }.getOrDefault(emptyList())
                        }
                        showVersions = true
                    }
                }) { Text(stringResource(R.string.novel_external_change_view)) }
            },
            dismissButton = {
                TextButton(onClick = { showExternalChange = false }) {
                    Text(stringResource(R.string.novel_external_change_ok))
                }
            },
        )
    }

    pendingRestore?.let { picked ->
        AlertDialog(
            onDismissRequest = { pendingRestore = null },
            title = { Text(stringResource(R.string.novel_versions_restore_title)) },
            text = { Text(stringResource(R.string.novel_versions_restore_body, picked.reason, versionTime(picked.savedAt))) },
            confirmButton = {
                TextButton(onClick = {
                    pendingRestore = null
                    scope.launch {
                        // 先把正在打的字存下来（也会进历史版本），再退回。
                        if (!persist(force = false)) {
                            versionError = context.getString(R.string.novel_versions_restore_save_first)
                            return@launch
                        }
                        val restored = withContext(Dispatchers.IO) {
                            runCatching { repository.restoreChapterVersion(workId, chapterId, picked.file.name) }
                        }
                        restored.onSuccess {
                            content = it
                            diskBaseline = it
                            isDirty = false
                            saveState = NovelSaveState.SAVED
                            showVersions = false
                        }.onFailure { versionError = it.message ?: it.toString() }
                    }
                }) { Text(stringResource(R.string.novel_versions_restore_confirm)) }
            },
            dismissButton = {
                TextButton(onClick = { pendingRestore = null }) {
                    Text(stringResource(R.string.novel_workspace_cancel))
                }
            },
        )
    }

    if (showDiscardOnSaveFailure) {
        NovelConfirmDialog(
            title = stringResource(R.string.novel_editor_leave_unsaved_title),
            body = stringResource(R.string.novel_editor_leave_unsaved_body),
            confirmLabel = stringResource(R.string.novel_editor_leave_unsaved_confirm),
            cancelLabel = stringResource(R.string.novel_editor_leave_unsaved_stay),
            destructive = true,
            onDismiss = { showDiscardOnSaveFailure = false },
            onConfirm = {
                showDiscardOnSaveFailure = false
                isDirty = false
                onBack()
            },
        )
    }

    if (showRename) {
        NovelTextInputDialog(
            title = stringResource(R.string.novel_action_rename_chapter),
            label = stringResource(R.string.novel_chapters_chapter_hint),
            initialValue = chapter?.title.orEmpty(),
            confirmLabel = stringResource(R.string.novel_action_save),
            cancelLabel = stringResource(R.string.novel_workspace_cancel),
            confirmEnabled = !isRenaming,
            errorMessage = renameError,
            onDismiss = {
                showRename = false
                renameError = null
            },
            onConfirm = { applyRename(it) },
        )
    }
}

@Composable
private fun EditorStatusBar(
    chapter: NovelChapter,
    saveState: NovelSaveState,
    wordCount: Int,
    sessionDelta: Int,
    metaError: String?,
    sealTick: Int,
    showStatus: Boolean,
    onSetStatus: (NovelChapterStatus) -> Unit,
    onOpenDisplay: () -> Unit,
) {
    val saveLabel = stringResource(
        when (saveState) {
            NovelSaveState.SAVED -> R.string.novel_editor_saved
            NovelSaveState.UNSAVED -> R.string.novel_editor_unsaved
            NovelSaveState.SAVING -> R.string.novel_editor_saving
            NovelSaveState.FAILED -> R.string.novel_editor_save_failed
        },
    )
    val saveColor by animateColorAsState(
        targetValue = when {
            metaError != null -> NovelDanger
            saveState == NovelSaveState.FAILED -> NovelDanger
            saveState == NovelSaveState.UNSAVED -> NovelWarning
            else -> NovelTextSecondary
        },
        animationSpec = tween(220),
        label = "novelSaveColor",
    )
    val statusMenuDescription = stringResource(
        R.string.novel_action_set_status,
        chapter.title.ifBlank { chapter.id },
    )
    val displayDescription = stringResource(R.string.novel_editor_display)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = NovelRhythm.rowMinHeight)
            .background(NovelCardSurface)
            .padding(horizontal = NovelRhythm.screenHorizontalPadding, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (showStatus) {
            NovelStatusChip(
                status = chapter.status,
                menuDescription = statusMenuDescription,
                onSelect = onSetStatus,
            )
            Spacer(Modifier.width(NovelRhythm.interRowGap))
        }
        // [T-novel-polish] 「已保存 / 未保存 / 保存中」换字时淡入淡出，不再一跳一跳。
        AnimatedContent(
            targetState = metaError ?: saveLabel,
            transitionSpec = { fadeIn(tween(180)) togetherWith fadeOut(tween(120)) },
            label = "novelSaveLabel",
        ) { label ->
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = saveColor,
            )
        }
        if (sealTick > 0 && metaError == null) {
            Spacer(Modifier.width(6.dp))
            NovelSealStamp(trigger = sealTick)
        }
        Spacer(Modifier.weight(1f))
        CountRoll(stringResource(R.string.novel_editor_word_count, wordCount)) { count ->
            Text(text = count, style = MaterialTheme.typography.labelSmall, color = NovelTextSecondary)
        }
        // [T-novel-polish] 本次打开以来多写（或删）了多少字。
        val deltaDescription = stringResource(R.string.novel_editor_session_delta_cd, sessionDelta)
        AnimatedVisibility(
            visible = sessionDelta != 0,
            enter = fadeIn() + expandHorizontally(),
            exit = fadeOut() + shrinkHorizontally(),
        ) {
            Text(
                text = "%+d".format(sessionDelta),
                style = MaterialTheme.typography.labelSmall,
                color = if (sessionDelta > 0) NovelAccent else NovelTextTertiary,
                modifier = Modifier
                    .padding(start = 6.dp)
                    .semantics { contentDescription = deltaDescription },
            )
        }
        TextButton(
            onClick = onOpenDisplay,
            modifier = Modifier.semantics { contentDescription = displayDescription },
        ) {
            Text(
                text = "Aa",
                style = MaterialTheme.typography.bodyMedium,
                color = NovelAccent,
            )
        }
    }
}

private const val PREFS_NAME = "novel_editor_prefs"
private const val DISPLAY_PREVIEW_CHARS = 90
private const val KEY_FONT_SIZE = "font_size_sp"
private const val KEY_LINE_SPACING = "line_spacing"
private const val DEFAULT_FONT_SIZE = 19f
private const val DEFAULT_LINE_SPACING = 1.6f
private const val MIN_FONT_SIZE = 14f
private const val MAX_FONT_SIZE = 26f
private const val MIN_LINE_SPACING = 1.2f
private const val MAX_LINE_SPACING = 2.2f
private const val AUTO_SAVE_DELAY_MS = 1_200L
private const val WORD_COUNT_DEBOUNCE_MS = 300L

/** [T-novel-editor-adjacent] 一次 IO 读出的编辑器首屏数据。 */
private data class Data(
    val chapter: NovelChapter?,
    val content: String,
    val sessionId: String?,
    val prevId: String?,
    val nextId: String?,
    /** [T-novel-xuanzhi-fix] 作品级文艺字体开关。 */
    val serif: Boolean = false,
)


/** [T-novel-find-replace] 把正文里所有匹配处涂上淡底色；字符位置不变，所以光标映射用 Identity。 */
private fun findHighlight(query: String, mark: androidx.compose.ui.graphics.Color): VisualTransformation {
    if (query.isEmpty()) return VisualTransformation.None
    return VisualTransformation { text ->
        val hits = NovelTextFind.matches(text.text, query)
        if (hits.isEmpty()) {
            TransformedText(text, OffsetMapping.Identity)
        } else {
            val style = SpanStyle(background = mark)
            val builder = AnnotatedString.Builder(text)
            hits.forEach { builder.addStyle(style, it.first, it.last + 1) }
            TransformedText(builder.toAnnotatedString(), OffsetMapping.Identity)
        }
    }
}

private fun versionTime(millis: Long): String =
    java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.getDefault()).format(java.util.Date(millis))

/** [T-novel-undo] 历史版本列表：最新在前，点一条再确认才退回。 */
@Composable
private fun ChapterVersionsDialog(
    versions: List<ChapterVersions.Version>,
    errorMessage: String?,
    onPick: (ChapterVersions.Version) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.novel_versions_title)) },
        text = {
            Column {
                if (errorMessage != null) {
                    Text(errorMessage, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    Spacer(Modifier.height(8.dp))
                }
                if (versions.isEmpty()) {
                    Text(
                        stringResource(R.string.novel_versions_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = NovelTextSecondary,
                    )
                } else {
                    LazyColumn(modifier = Modifier.heightIn(max = 360.dp)) {
                        items(versions, key = { it.file.name }) { v ->
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onPick(v) }
                                    .padding(vertical = 10.dp),
                            ) {
                                Text(
                                    "${v.reason} · ${versionTime(v.savedAt)}",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = NovelTextPrimary,
                                )
                                Text(
                                    stringResource(R.string.novel_versions_chars, v.chars),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = NovelTextTertiary,
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.novel_editor_done)) }
        },
    )
}

/** [T-novel-polish] 正文末尾的翻章入口：写完一章顺手翻，不用再进右上角菜单。 */
@Composable
private fun ChapterEndNav(
    hasPrev: Boolean,
    hasNext: Boolean,
    onPrev: () -> Unit,
    onNext: () -> Unit,
) {
    if (!hasPrev && !hasNext) return
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 40.dp, bottom = 24.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (hasPrev) {
            TextButton(onClick = onPrev) {
                Icon(
                    Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                    contentDescription = null,
                    tint = NovelTextSecondary,
                )
                Text(
                    text = stringResource(R.string.novel_editor_prev_chapter),
                    style = MaterialTheme.typography.labelLarge,
                    color = NovelTextSecondary,
                )
            }
        }
        Spacer(Modifier.weight(1f))
        if (hasNext) {
            TextButton(onClick = onNext) {
                Text(
                    text = stringResource(R.string.novel_editor_next_chapter),
                    style = MaterialTheme.typography.labelLarge,
                    color = NovelAccent,
                )
                Icon(
                    Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = null,
                    tint = NovelAccent,
                )
            }
        }
    }
}

/** [T-novel-polish] 顶上一条 2dp 细线：长度 = 正文滚到哪儿。只在绘制阶段读滚动值，不触发重组。 */
@Composable
private fun NovelScrollProgressLine(
    scroll: androidx.compose.foundation.ScrollState,
    modifier: Modifier = Modifier,
) {
    val color = NovelAccent.copy(alpha = 0.55f)
    val fraction = remember(scroll) {
        derivedStateOf {
            val max = scroll.maxValue
            if (max <= 0 || max == Int.MAX_VALUE) 0f else (scroll.value.toFloat() / max).coerceIn(0f, 1f)
        }
    }
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(2.dp)
            .drawBehind {
                val f = fraction.value
                if (f > 0f) drawRect(color = color, size = Size(size.width * f, size.height))
            },
    )
}

/** [T-novel-focus] 专注模式右上角的淡色出口，按下变实。 */
@Composable
private fun FocusExitChip(onClick: () -> Unit) {
    val haptic = LocalHapticFeedback.current
    Text(
        text = stringResource(R.string.novel_focus_exit),
        style = MaterialTheme.typography.labelMedium,
        color = NovelTextTertiary,
        modifier = Modifier
            .padding(top = 6.dp, end = 10.dp)
            .clip(RoundedCornerShape(50))
            .background(MaterialTheme.colorScheme.surfaceContainerLowest.copy(alpha = 0.72f))
            .clickable {
                haptic.performHapticFeedback(HapticFeedbackType.ContextClick)
                onClick()
            }
            .padding(horizontal = 12.dp, vertical = 6.dp),
    )
}

/**
 * [T-novel-focus] 专注时藏起状态栏和导航栏（从边缘滑一下会临时出现），
 * 退出专注或离开页面时一定放回来。
 */
@Composable
private fun FocusSystemBars(hidden: Boolean) {
    val view = androidx.compose.ui.platform.LocalView.current
    DisposableEffect(hidden, view) {
        val window = (view.context as? android.app.Activity)?.window
        val controller = window?.let { androidx.core.view.WindowCompat.getInsetsController(it, view) }
        if (hidden && controller != null) {
            controller.systemBarsBehavior =
                androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(androidx.core.view.WindowInsetsCompat.Type.systemBars())
        }
        onDispose {
            if (hidden) controller?.show(androidx.core.view.WindowInsetsCompat.Type.systemBars())
        }
    }
}
