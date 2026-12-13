package com.ai.assistance.quro.ui.novel

import androidx.activity.compose.BackHandler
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
import com.ai.assistance.quro.MinisApp
import com.ai.assistance.quro.R
import com.ai.assistance.quro.core.novel.NovelBookExport
import com.ai.assistance.quro.core.novel.NovelFontStore
import java.io.File
import com.ai.assistance.quro.core.novel.NovelRepository
import com.ai.assistance.quro.core.novel.NovelWork
import com.ai.assistance.quro.ui.settings.SettingsRow
import com.ai.assistance.quro.ui.settings.SettingsScaffold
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
    /** [T-novel-session-binding] 跳到与该作品绑定的聊天会话。 */
    onOpenSession: (String) -> Unit,
    /** [T-novel-graph-entry] 跳到该书的关系图。 */
    onOpenGraph: (String) -> Unit,
    /**
     * [T-novel-no-private-fallback] 跳到「挂载外部文件夹」设置页。
     * 没有可建书的工作区时，新建入口只引导用户去绑文件夹，不再悄悄存进软件私有目录。
     */
    onOpenMountSettings: () -> Unit,
    /** [T-novel-workspace-sections] 工作区的书 → 资料板块页（目录树，只读）。 */
    onOpenSections: (String) -> Unit,
    /** [T-task-board] 顶栏 → 任务栏（助理派给子代理的活）。 */
    onOpenTasks: () -> Unit,
    /** [T-novel-bookshelf] 「接着写」卡 → 直接打开那一章（workId, chapterId）。 */
    onOpenChapter: (String, String) -> Unit = { _, _ -> },
) {
    val context = LocalContext.current
    val repository = remember(context) { NovelRepository.fromContext(context) }
    val scope = rememberCoroutineScope()

    var works by remember { mutableStateOf<List<NovelWork>>(emptyList()) }
    var isLoading by remember { mutableStateOf(true) }
    // [T-assistant-carry-over] 今天之前没做完的活有几件（0 = 不显示提醒条）
    var carryOverCount by remember { mutableStateOf(0) }
    var showCreate by remember { mutableStateOf(false) }
    // [T-novel-workspace-truth] 新书建在哪个工作区：两个以上候选时先让用户选一次，不替他猜。
    // [T-novel-no-private-fallback] 候选为空 = 没有能放新书的文件夹 → 只弹引导，不建书。
    var createTargets by remember { mutableStateOf<List<Pair<String, File>>>(emptyList()) }
    var showTargetPick by remember { mutableStateOf(false) }
    var createTarget by remember { mutableStateOf<Pair<String, File>?>(null) }
    var showNeedWorkspace by remember { mutableStateOf(false) }
    var isCreating by remember { mutableStateOf(false) }
    // [T-novel-xuanzhi-2] 第二批 ⑤：建好后展开给用户看的骨架树（书名 + 条目），null = 不显示
    var scaffoldReveal by remember { mutableStateOf<Pair<String, List<ScaffoldEntry>>?>(null) }
    var createError by remember { mutableStateOf<String?>(null) }
    // 行操作：重命名 / 删除的目标作品（同一时刻只可能有一个）
    var renameTarget by remember { mutableStateOf<NovelWork?>(null) }
    var deleteTarget by remember { mutableStateOf<NovelWork?>(null) }
    var isActing by remember { mutableStateOf(false) }
    var actionError by remember { mutableStateOf<String?>(null) }
    // [T-novel-literary-font] 作品级文艺字体：待确认的作品 + 下载进度（null=没在下）+ 失败原因
    var serifTarget by remember { mutableStateOf<NovelWork?>(null) }
    var serifProgress by remember { mutableStateOf<Float?>(null) }
    var serifError by remember { mutableStateOf<String?>(null) }
    // [T-novel-session-binding] 绑定会话：picker 打开时现拉最近会话，页面不常驻订阅
    var sessionPickerFor by remember { mutableStateOf<NovelWork?>(null) }
    // [T-novel-packs] 写作插件包对话框：哪本书（工作区的书才有）
    var packsTarget by remember { mutableStateOf<Pair<File, String?>?>(null) }
    var sessionChoices by remember { mutableStateOf<List<SessionChoice>>(emptyList()) }
    var isSessionLoading by remember { mutableStateOf(false) }

    suspend fun loadWorks(showLoading: Boolean) {
        if (showLoading) isLoading = true
        // [T-novel-workspace-truth] 两份事实并列显示：软件私有索引里的旧书 + 工作区目录里的书。
        // 合并只在这里做，绝不下沉进 loadWorks()——那条链会写回 works.json，
        // 把工作区的书抄进私有索引就变成两边各写各的，正是要消灭的状态。
        // [T-novel-bookshelf] 书架按最近动过的排：刚写过的那本总在最上面
        works = withContext(Dispatchers.IO) {
            (repository.loadWorks() + repository.workspaceWorks()).sortedByDescending { it.updatedAt }
        }
        // [T-assistant-carry-over] 跨天接续：顺手数一下昨天及更早没做完的活。读不到就当 0，不挡作品列表。
        carryOverCount = withContext(Dispatchers.IO) {
            runCatching {
                val dao = com.ai.assistance.quro.data.db.AppDatabase
                    .getInstance(context.applicationContext).agentRuntimeDao()
                val tasks = dao.recentTasks(com.ai.assistance.quro.agent.runtime.TaskBoard.DEFAULT_LIMIT)
                com.ai.assistance.quro.agent.runtime.TaskBoard.carryOver(
                    com.ai.assistance.quro.agent.runtime.TaskBoard.cards(tasks, emptyList()),
                    startOfTodayMillis(),
                ).size
            }.getOrDefault(0)
        }
        if (showLoading) isLoading = false
    }

    suspend fun loadSessionChoices() {
        isSessionLoading = true
        val chat = (context.applicationContext as? MinisApp)?.chatRepositoryOrNull
        sessionChoices = withContext(Dispatchers.IO) {
            chat?.dao?.listSessions()
                ?.filterNot { it.isChild }
                ?.sortedByDescending { it.updatedAt }
                ?.take(30)
                ?.map { SessionChoice(it.id, it.title?.ifBlank { null } ?: it.id) }
                ?: emptyList()
        }
        isSessionLoading = false
    }

    LaunchedEffect(Unit) { loadWorks(showLoading = true) }

    // [T-novel-workspace-truth] 新建入口统一走这里：先算候选工作区（扫目录是文件 IO），
    // 两个以上候选就先让用户选地点，只有一个就直接建，一个都没有就引导去绑定文件夹。
    // [T-novel-no-private-fallback] 2026-12-09 定稿「存储一律手动选文件夹」：以前没绑文件夹时
    // 会退回私有索引 filesDir/novel，书建在用户看不见、备份不了的地方，这条退路取消。
    fun openCreate() {
        actionError = null
        scope.launch {
            createTargets = withContext(Dispatchers.IO) { repository.workspaceCreateTargets(context) }
            if (createTargets.isEmpty()) {
                showNeedWorkspace = true
            } else if (createTargets.size > 1) {
                showTargetPick = true
            } else {
                createTarget = createTargets.firstOrNull()
                showCreate = true
            }
        }
    }

    // [T-novel-ui-polish-2] 离开工作台时重置卷轴播放记录，下次再进工作台重新展一次
    val leaveWorkbench: () -> Unit = {
        NovelScrollUnrollSeen.reset()
        onBack()
    }
    BackHandler { leaveWorkbench() }

    SettingsScaffold(
        title = stringResource(R.string.novel_workspace_title),
        onBack = leaveWorkbench,
        actions = {
            // [T-collab-feed] 协作动态改从首页进，这里只留「上次没做完」横幅。
            IconButton(onClick = { openCreate() }) {
                Icon(
                    Icons.Default.Add,
                    contentDescription = stringResource(R.string.novel_workspace_create_work),
                )
            }
        },
    ) {
        // [T-assistant-carry-over] 新的一天打开小说写作，先提醒上次没做完的活。
        if (carryOverCount > 0) {
            NovelGlassSection(header = null) {
                SettingsRow(
                    title = stringResource(R.string.novel_tasks_carry_over_banner, carryOverCount),
                    subtitle = stringResource(R.string.novel_tasks_carry_over_banner_hint),
                    onClick = onOpenTasks,
                    showDivider = false,
                )
            }
        }
        // [T-novel-ui-polish] 解绑失败、插件包找不到书目录时，错误原来只写进 actionError，
        // 而它只在改名/删除/绑定对话框里显示——没开对话框就等于静默失败。没对话框时在页顶显示。
        val pageError = actionError.takeIf {
            renameTarget == null && deleteTarget == null && sessionPickerFor == null
        }
        if (pageError != null) {
            NovelGlassSection(header = null) {
                SettingsRow(
                    title = pageError,
                    subtitle = stringResource(R.string.novel_error_tap_to_dismiss),
                    onClick = { actionError = null },
                    showDivider = false,
                )
            }
        }
        // [T-novel-bookshelf] 「接着写」：全部书里最近改过的那一章，一下回到编辑页。
        val recent = remember(works) {
            works.flatMap { w -> w.chapters.map { w to it } }.maxByOrNull { it.second.updatedAt }
        }
        if (!isLoading && recent != null) {
            val (recentWork, recentChapter) = recent
            NovelContinueCard(
                bookTitle = recentWork.title.ifBlank { recentWork.id },
                chapterTitle = recentChapter.title.ifBlank { recentChapter.id },
                meta = stringResource(
                    R.string.novel_continue_meta,
                    recentWork.title.ifBlank { recentWork.id },
                    recentChapter.wordCount,
                    novelRelativeTime(recentChapter.updatedAt),
                ),
                literary = recentWork.serifFont,
                onClick = { onOpenChapter(recentWork.id, recentChapter.id) },
            )
        }
        when {
            // [T-novel-bookshelf] 骨架屏和书架行同高，数据到了不跳版
            isLoading -> NovelSkeletonList()
            works.isEmpty() -> NovelEmptyState(
                title = stringResource(R.string.novel_workspace_empty_title),
                body = stringResource(R.string.novel_workspace_empty_body),
                actionLabel = stringResource(R.string.novel_workspace_create_work),
                onAction = { openCreate() },
            )
            // [T-novel-xuanzhi-2] 第二批 ①：书架卡进页时像卷轴从上往下展开（书再各自错开浮现，第一批）。
            // [T-novel-ui-polish-2] 每次进入工作台只播一次，从目录页返回时不重播。
            else -> {
                val playUnroll = remember { NovelScrollUnrollSeen.consumePlay("works") }
                NovelScrollUnroll(play = playUnroll) { NovelGlassSection(
                header = stringResource(R.string.novel_workspace_section_works),
                footer = stringResource(R.string.novel_workspace_section_works_footer),
            ) {
                works.forEachIndexed { index, work ->
                  // [T-novel-xuanzhi] 书架错开浮现：首屏每本书错开 90ms 从下往上浮出（第 9 本起不再加延迟）。
                  NovelStaggerReveal(index = index.coerceAtMost(8), play = playUnroll) {
                    // [T-novel-bookshelf] 书架行：书封 + 衬线书名 + 统计 + 上次动笔时间 + 小标签
                    NovelBookRow(
                        title = work.title.ifBlank { work.id },
                        meta = stringResource(
                            R.string.novel_workspace_work_subtitle,
                            work.volumes.size,
                            work.chapters.size,
                            work.totalWordCount(),
                        ),
                        edited = stringResource(R.string.novel_book_edited, novelRelativeTime(work.updatedAt)),
                        tags = buildList {
                            // [T-novel-session-binding] 绑定状态在列表上要看得见，否则用户
                            // 只能点开 ⋯ 才知道这本书有没有会话。
                            if (work.sessionId != null) add(stringResource(R.string.novel_session_bound))
                            // 私有索引里的老书要一眼认得出：它们不在工作区文件夹里，能做的事不一样。
                            if (!repository.isWorkspaceWork(work.id)) add(stringResource(R.string.novel_book_private_tag))
                        },
                        onClick = { onOpenWork(work.id) },
                        showDivider = index != works.lastIndex,
                        literary = work.serifFont,
                        trailing = {
                            NovelActionsMenu(
                                entries = buildList {
                                    // [T-novel-workspace-truth] 工作区的书这一版只读：
                                    // 改名/删除/绑会话都要写私有索引或写文件（文艺字体例外，见下），
                                    // 写路径没接之前不给入口——给了就是拿错地方去改用户的稿。
                                    val wsWork = repository.isWorkspaceWork(work.id)
                                    // [T-novel-work-inherit] 工作区的书也能绑会话（绑定记在应用偏好里），
                                    // 绑上之后这段对话和它派出的子代理，AI 工具缺省都用这本书。
                                    if (work.sessionId == null) {
                                        add(
                                            NovelActionEntry(
                                                label = stringResource(R.string.novel_session_bind),
                                                onClick = {
                                                    actionError = null
                                                    sessionPickerFor = work
                                                    scope.launch { loadSessionChoices() }
                                                },
                                            ),
                                        )
                                    } else {
                                        add(
                                            NovelActionEntry(
                                                label = stringResource(R.string.novel_session_open),
                                                // 这里不能直接传 work.sessionId：条件加了 !wsWork 之后，
                                                // else 分支不再保证它非空，智能类型推断会断掉
                                                // （CI: actual String? but String expected）。
                                            onClick = { work.sessionId?.let(onOpenSession) },
                                            ),
                                        )
                                        add(
                                            NovelActionEntry(
                                                label = stringResource(R.string.novel_session_unbind),
                                                onClick = {
                                                    actionError = null
                                                    scope.launch {
                                                        runCatching {
                                                            withContext(Dispatchers.IO) {
                                                                repository.unbindSession(work.id)
                                                            }
                                                        }.onFailure {
                                                            actionError = it.message ?: it.toString()
                                                        }
                                                        loadWorks(showLoading = false)
                                                    }
                                                },
                                            ),
                                        )
                                    }
                                    // [T-novel-workspace-sections] 工作区的书才有资料目录可看
                                    if (wsWork) add(
                                        NovelActionEntry(
                                            label = stringResource(R.string.novel_action_sections),
                                            onClick = { onOpenSections(work.id) },
                                        ),
                                    )
                                    // [T-novel-packs] 写作插件包：按题材装流派技能 + 快捷指令
                                    if (wsWork) add(
                                        NovelActionEntry(
                                            label = stringResource(R.string.novel_packs_title),
                                            onClick = {
                                                actionError = null
                                                scope.launch {
                                                    val dir = withContext(Dispatchers.IO) {
                                                        repository.workspaceProjectDir(work.id)
                                                    }
                                                    if (dir == null) {
                                                        actionError = context.getString(R.string.novel_packs_no_dir)
                                                    } else {
                                                        packsTarget = dir to work.sessionId
                                                    }
                                                }
                                            },
                                        ),
                                    )
                                    if (!wsWork) add(
                                        NovelActionEntry(
                                            label = stringResource(R.string.novel_action_graph),
                                            onClick = { onOpenGraph(work.id) },
                                        ),
                                    )
                                    // [T-novel-export-book] 整本书拼成一个 txt 交给系统分享（投稿、发人看、备份）。
                                    // 只读书，不改书里任何文件。
                                    add(
                                        NovelActionEntry(
                                            label = stringResource(R.string.novel_action_export_book),
                                            onClick = {
                                                actionError = null
                                                scope.launch {
                                                    runCatching {
                                                        withContext(Dispatchers.IO) {
                                                            NovelBookExport.export(context, repository, work.id)
                                                        }
                                                    }.onSuccess { file ->
                                                        shareBookExport(context, file)?.let { actionError = it }
                                                    }.onFailure {
                                                        actionError = it.message ?: it.toString()
                                                    }
                                                }
                                            },
                                        ),
                                    )
                                    // [T-novel-literary-font] 作品级开关。默认关——几十 MB 的下载
                                    // 不能在用户不知情时发生，所以这里只「打开对话框」，
                                    // 真正下载要他再点一次「下载并开启」。
                                    // [T-novel-font-full] 工作区的书也给：开关记在应用偏好里，不写书目录。
                                    add(
                                        NovelActionEntry(
                                            label = stringResource(R.string.novel_action_serif_font),
                                            onClick = {
                                                serifError = null
                                                serifProgress = null
                                                serifTarget = work
                                            },
                                        ),
                                    )
                                    if (!wsWork) add(
                                        NovelActionEntry(
                                            label = stringResource(R.string.novel_action_rename),
                                            onClick = {
                                                actionError = null
                                                renameTarget = work
                                            },
                                        ),
                                    )
                                    if (!wsWork) add(
                                        NovelActionEntry(
                                            label = stringResource(R.string.novel_action_delete),
                                            destructive = true,
                                            onClick = {
                                                actionError = null
                                                deleteTarget = work
                                            },
                                        ),
                                    )
                                },
                                contentDescription = stringResource(R.string.novel_action_more),
                            )
                        },
                    )
                  }
                }
            } }
            }
        }
    }

    scaffoldReveal?.let { (bookTitle, entries) ->
        NovelScaffoldRevealDialog(
            bookTitle = bookTitle,
            entries = entries,
            onDismiss = { scaffoldReveal = null },
        )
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
                            // [T-novel-workspace-truth] 用户建的书就该在工作区里——
                            // 私有目录那份用户打不开、改不了、备份不了。
                            // [T-novel-no-private-fallback] 不再退回私有索引：对话框打开后文件夹
                            // 被解绑了（极少见）就原样报错，让用户去绑，不偷偷换地方存。
                            // 扫目录/读配置是文件 IO，别放主线程
                            val target = createTarget ?: withContext(Dispatchers.IO) {
                                repository.preferredWorkspaceTarget(context)
                            }
                            if (target == null) {
                                createError = context.getString(R.string.novel_workspace_need_folder_body)
                                return@launch
                            }
                            val created = withContext(Dispatchers.IO) { repository.createWorkspaceWork(target, title) }
                            // [T-novel-xuanzhi-2] 从磁盘读回刚铺好的树；读不到就不弹，建书本身不受影响
                            val entries = withContext(Dispatchers.IO) {
                                repository.workspaceProjectDir(created.id)?.let { readScaffoldEntries(it) }.orEmpty()
                            }
                            showCreate = false
                            loadWorks(showLoading = false)
                            if (entries.isNotEmpty()) scaffoldReveal = created.title.ifBlank { title } to entries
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

    // [T-novel-no-private-fallback] 没有能放新书的文件夹：说清楚原因，给一个直达按钮。
    if (showNeedWorkspace) {
        NovelConfirmDialog(
            title = stringResource(R.string.novel_workspace_need_folder_title),
            body = stringResource(R.string.novel_workspace_need_folder_body),
            confirmLabel = stringResource(R.string.novel_workspace_need_folder_go),
            cancelLabel = stringResource(R.string.novel_workspace_cancel),
            onDismiss = { showNeedWorkspace = false },
            onConfirm = {
                showNeedWorkspace = false
                onOpenMountSettings()
            },
            destructive = false,
        )
    }

    // [T-novel-ui-polish] 两个以上工作区时先选新书放哪儿。以前只把 showTargetPick 置真、
    // 却没有对话框读它，挂了两个文件夹的用户点「新建作品」什么都不发生。
    if (showTargetPick) {
        NovelSessionPickerDialog(
            title = stringResource(R.string.novel_workspace_pick_target),
            choices = createTargets.mapIndexed { i, (name, dir) -> i.toString() to (if (dir.name == name) name else "$name · ${dir.name}") },
            isLoading = false,
            errorMessage = null,
            cancelLabel = stringResource(R.string.novel_workspace_cancel),
            onDismiss = { showTargetPick = false },
            onPick = { picked ->
                createTarget = picked.toIntOrNull()?.let { createTargets.getOrNull(it) }
                showTargetPick = false
                showCreate = createTarget != null
            },
        )
    }

    // [T-novel-literary-font] 一个对话框管两个方向：没开就「下载并开启」，
    // 已开就「关闭」。下载进度写进正文而不是另起一个弹窗，避免两层浮层打架。
    val serifWork = serifTarget
    packsTarget?.let { (dir, sid) ->
        NovelPacksDialog(projectDir = dir, sessionId = sid, onDismiss = { packsTarget = null })
    }

    if (serifWork != null) {
        val turningOn = !serifWork.serifFont
        NovelConfirmDialog(
            title = stringResource(R.string.novel_serif_dialog_title),
            body = buildString {
                append(stringResource(R.string.novel_serif_dialog_body))
                serifProgress?.let {
                    append('\n')
                    append(stringResource(R.string.novel_serif_downloading, (it * 100f).toInt()))
                }
            },
            confirmLabel = stringResource(
                if (turningOn) R.string.novel_serif_enable else R.string.novel_serif_disable,
            ),
            cancelLabel = stringResource(R.string.novel_workspace_cancel),
            confirmEnabled = serifProgress == null,
            errorMessage = serifError,
            destructive = !turningOn,
            onDismiss = {
                serifTarget = null
                serifProgress = null
                serifError = null
            },
            onConfirm = {
                if (turningOn) {
                    serifError = null
                    serifProgress = 0f
                    scope.launch {
                        val res = NovelFontStore.download(context) { serifProgress = it }
                        if (res.isSuccess) {
                            withContext(Dispatchers.IO) {
                                runCatching { repository.setSerifFont(serifWork.id, true) }
                            }
                            serifTarget = null
                            serifProgress = null
                            loadWorks(showLoading = false)
                        } else {
                            serifProgress = null
                            val reason = res.exceptionOrNull()?.message
                                ?: res.exceptionOrNull()?.javaClass?.simpleName
                                ?: "unknown"
                            serifError = context.getString(
                                R.string.novel_serif_failed,
                                reason,
                            )
                        }
                    }
                } else {
                    scope.launch {
                        withContext(Dispatchers.IO) {
                            runCatching { repository.setSerifFont(serifWork.id, false) }
                        }
                        serifTarget = null
                        loadWorks(showLoading = false)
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

    val bindingTarget = sessionPickerFor
    if (bindingTarget != null) {
        NovelSessionPickerDialog(
            title = stringResource(
                R.string.novel_session_picker_title,
                bindingTarget.title.ifBlank { bindingTarget.id },
            ),
            choices = sessionChoices.map { it.id to it.title },
            isLoading = isSessionLoading,
            errorMessage = actionError,
            cancelLabel = stringResource(R.string.novel_workspace_cancel),
            onDismiss = {
                sessionPickerFor = null
                actionError = null
            },
            onPick = { sessionId ->
                scope.launch {
                    runCatching {
                        withContext(Dispatchers.IO) {
                            repository.bindSession(bindingTarget.id, sessionId)
                        }
                    }.onSuccess {
                        sessionPickerFor = null
                        actionError = null
                        loadWorks(showLoading = false)
                    }.onFailure { actionError = it.message ?: it.toString() }
                }
            },
        )
    }
}

/** 会话选择器的轻量行：只带界面要用的两列。 */
private data class SessionChoice(val id: String, val title: String)

/**
 * [T-novel-export-book] 把导出的整本书交给系统分享面板（存到文件、发微信、发邮箱都在那里选）。
 * 成功返回 null；失败返回给人看的一句话。
 */
private fun shareBookExport(context: android.content.Context, file: File): String? = try {
    val uri = androidx.core.content.FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    val intent = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(android.content.Intent.EXTRA_STREAM, uri)
        putExtra(android.content.Intent.EXTRA_SUBJECT, file.name)
        clipData = android.content.ClipData.newRawUri(file.name, uri)
        addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    val chooser = android.content.Intent.createChooser(intent, context.getString(R.string.novel_action_export_book))
    chooser.addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
    if (context !is android.app.Activity) chooser.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
    context.startActivity(chooser)
    null
} catch (e: Exception) {
    context.getString(R.string.novel_export_book_failed, e.message ?: e.toString())
}
