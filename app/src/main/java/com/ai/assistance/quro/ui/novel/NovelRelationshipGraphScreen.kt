package com.ai.assistance.quro.ui.novel

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.TaskAlt
import androidx.compose.material.icons.outlined.ZoomOutMap
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ai.assistance.quro.R
import com.ai.assistance.quro.core.novel.NovelRepository
import com.ai.assistance.quro.core.novel.graph.GraphPerson
import com.ai.assistance.quro.core.novel.graph.GraphStore
import com.ai.assistance.quro.core.novel.graph.NovelRelationship
import com.ai.assistance.quro.core.novel.graph.PersonRole
import com.ai.assistance.quro.core.novel.graph.RelationGraphGenerator
import com.ai.assistance.quro.core.novel.graph.RelationKind
import com.ai.assistance.quro.ui.components.GlassIconButton
import com.ai.assistance.quro.ui.components.GlassPill
import com.ai.assistance.quro.ui.components.GlassPillItem
import com.ai.assistance.quro.ui.novel.graph.GraphCamera
import com.ai.assistance.quro.ui.novel.graph.GraphMetrics
import com.ai.assistance.quro.ui.novel.graph.GraphModel
import com.ai.assistance.quro.ui.novel.graph.GraphSelection
import com.ai.assistance.quro.ui.novel.graph.GraphStyle
import com.ai.assistance.quro.ui.novel.graph.RelationGraphLayout
import com.ai.assistance.quro.ui.novel.graph.RelationGraphLayout.Pt
import com.ai.assistance.quro.ui.novel.graph.RelationGraphView
import com.ai.assistance.quro.ui.novel.graph.firstGlyph
import com.ai.assistance.quro.ui.settings.SettingsRow
import com.ai.assistance.quro.ui.settings.SettingsScaffold
import com.ai.assistance.quro.ui.settings.SettingsSection
import com.ai.assistance.quro.ui.theme.ChatColors
import com.ai.assistance.quro.ui.theme.glassBackdrop
import com.ai.assistance.quro.ui.theme.glassPanel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

/**
 * 小说关系图。
 *
 * ## 两级结构
 * 1. **作品列表**：每本书一行，进入后看该书的关系图（从某本书的 ⋯ 进来则直接打开那本）。
 * 2. **关系图**：[RelationGraphView]，数据来自 `GraphStore.readGraph(workId)`（关系 + 人物表）。
 *
 * ## [T-novel-graph-ai] 图由 AI 写，样式由代码定
 * 用户不手填：AI 写章节时用 `novel_relation_graph` 工具顺手登记，页面上「让 AI 重新生成」
 * 会用默认模型读全书重建。页面每 [GraphMetrics.POLL_MS] 看一次图文件有没有变，AI 每写进一批，
 * 新人就在图上长出来。颜色、线型、尺寸全在 [GraphStyle] / [GraphMetrics]。
 */
@Composable
fun NovelRelationshipGraphScreen(
    onBack: () -> Unit,
    initialWorkId: String? = null,
) {
    val context = LocalContext.current
    val repository = remember(context) { NovelRepository.fromContext(context) }

    // [T-novel-workspace-truth] 关系图的书单同样并列两个来源
    // [T-novel-ui-polish] 扫工作区目录、数字数、读每本书的关系文件都是文件 IO，
    // 以前放在 remember 里主线程同步做，书多时进页会卡一下。改成后台读，读完前显示加载中。
    var works by remember { mutableStateOf<List<GraphWorkRow>?>(null) }
    var workId by remember { mutableStateOf(initialWorkId) }
    LaunchedEffect(Unit) {
        val rows = withContext(Dispatchers.IO) {
            val all = runCatching { repository.loadWorks() + repository.workspaceWorks() }.getOrDefault(emptyList())
            all.map { GraphWorkRow(it.id, it.title.ifBlank { it.id }, novelWorkSubtitle(context, it.id, it.chapters.size)) }
        }
        works = rows
        // 没指定书时默认打开第一本（老行为）；只有一本以上时返回键才回到书单。
        if (initialWorkId == null && workId == null) workId = rows.firstOrNull()?.id
    }

    val loadedWorks = works
    // 选中作品后进入画布；返回列表把 workId 清空。
    if (workId == null) {
        SettingsScaffold(title = stringResource(R.string.novel_graph_title), onBack = onBack) {
            if (loadedWorks == null) {
                NovelLoadingState(label = null)
            } else if (loadedWorks.isEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(NovelRhythm.screenHorizontalPadding),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Spacer(Modifier.height(48.dp))
                    Text(
                        text = stringResource(R.string.novel_graph_no_works_title),
                        style = MaterialTheme.typography.titleMedium,
                        color = NovelTextPrimary,
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = stringResource(R.string.novel_graph_no_works_body),
                        style = MaterialTheme.typography.bodySmall,
                        color = NovelTextSecondary,
                    )
                }
            } else {
                SettingsSection(
                    header = stringResource(R.string.novel_graph_pick_work),
                    footer = stringResource(R.string.novel_graph_pick_work_footer),
                ) {
                    loadedWorks.forEachIndexed { index, work ->
                        SettingsRow(
                            title = work.title,
                            subtitle = work.subtitle,
                            onClick = { workId = work.id },
                            showDivider = index != loadedWorks.lastIndex,
                        )
                    }
                }
            }
        }
        return
    }

    val currentId = workId.orEmpty()
    // [T-novel-ui-polish] 返回要和系统返回手势一致：
    // 从某本书的 ⋯ 直接进来的，返回就回那本书；从首页进来的，返回先回书单（书单再返回才离开）。
    // 以前顶栏箭头回书单、系统返回手势却直接离开，两个返回键去的地方不一样。
    val canvasBack: () -> Unit = if (initialWorkId != null) onBack else ({ workId = null })
    if (initialWorkId == null) BackHandler { workId = null }
    GraphWorkScreen(
        workId = currentId,
        onBack = canvasBack,
    )
}

/** 书单的一行：标题和副标题（章数 + 关系数）都在后台算好。 */
private data class GraphWorkRow(val id: String, val title: String, val subtitle: String)

// ───────────────────────────── 一本书的关系图 ─────────────────────────────

@Composable
private fun GraphWorkScreen(
    workId: String,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val dark = ChatColors.isDark
    val style = GraphStyle.of(dark)
    val density = LocalDensity.current
    val store = remember(context) { GraphStore.fromContext(context) }
    val scope = rememberCoroutineScope()

    var title by remember(workId) { mutableStateOf(workId) }
    var loaded by remember(workId) { mutableStateOf(false) }
    var model by remember(workId) { mutableStateOf(GraphModel.EMPTY) }
    var positions by remember(workId) { mutableStateOf<Map<String, Pt>>(emptyMap()) }
    val dragged = remember(workId) { mutableStateMapOf<String, Pt>() }
    val camera = remember(workId) { GraphCamera() }
    var selection by remember(workId) { mutableStateOf<GraphSelection>(GraphSelection.None) }
    var onlyFocus by remember(workId) { mutableStateOf(false) }
    var kinds by remember(workId) { mutableStateOf<Set<RelationKind>>(emptySet()) }
    var searching by remember(workId) { mutableStateOf(false) }
    var query by remember(workId) { mutableStateOf("") }
    var confirmRegenerate by remember { mutableStateOf(false) }
    var bottomPx by remember { mutableFloatStateOf(0f) }
    var topPx by remember { mutableFloatStateOf(0f) }
    val genStates by RelationGraphGenerator.states.collectAsState()
    val gen = genStates[workId]
    val running = gen is RelationGraphGenerator.State.Running

    LaunchedEffect(workId) {
        title = withContext(Dispatchers.IO) {
            runCatching { NovelRepository.fromContext(context).findWorkAny(workId)?.title }.getOrNull()
        }?.ifBlank { null } ?: workId
    }

    // 图文件一变就重读、续算布局：AI 每写进一批关系，图上就多出几个人。
    LaunchedEffect(workId) {
        var stamp = Long.MIN_VALUE
        while (isActive) {
            val s = withContext(Dispatchers.IO) { runCatching { store.graphStamp(workId) }.getOrDefault(0L) }
            if (s != stamp) {
                stamp = s
                val (rels, people) = withContext(Dispatchers.IO) {
                    runCatching { store.readGraph(workId) }
                        .getOrDefault(emptyList<NovelRelationship>() to emptyList<GraphPerson>())
                }
                val previous = positions + dragged.toMap()
                val (m, pos) = withContext(Dispatchers.Default) {
                    val built = GraphModel.build(rels, people)
                    built to RelationGraphLayout.compute(built, previous.filterKeys { id -> built.nodes.any { it.id == id } })
                }
                val grew = m.nodes.size > model.nodes.size && model.nodes.isNotEmpty()
                model = m
                positions = pos
                loaded = true
                // 选中的人、关系已经不在了就取消选中。
                when (val sel = selection) {
                    is GraphSelection.Person -> if (m.node(sel.id) == null) selection = GraphSelection.None
                    is GraphSelection.Link -> if (m.edges.none { it.key == sel.key }) selection = GraphSelection.None
                    GraphSelection.None -> Unit
                }
                // 生成中新长出来的人可能在屏幕外：没在看具体某人时，镜头跟着拉远一点。
                if (grew && RelationGraphGenerator.isRunning(workId) && selection == GraphSelection.None) {
                    camera.fit(scope, RelationGraphLayout.bounds(m, pos), topPx, bottomPx)
                }
            }
            delay(GraphMetrics.POLL_MS)
        }
    }

    val focusIds: Set<String>? = remember(model, selection, onlyFocus) {
        val sel = selection
        if (onlyFocus && sel is GraphSelection.Person) model.neighbors(sel.id) + sel.id else null
    }

    fun posOf(id: String): Pt? = dragged[id] ?: positions[id]

    fun select(next: GraphSelection, moveCamera: Boolean) {
        selection = next
        if (next == GraphSelection.None) onlyFocus = false
        val id = (next as? GraphSelection.Person)?.id ?: return
        val p = posOf(id) ?: return
        val onScreen = camera.toScreen(p)
        val hidden = onScreen.y > camera.viewport.height * 0.52f || onScreen.y < topPx ||
            onScreen.x < 0f || onScreen.x > camera.viewport.width
        if (moveCamera || hidden) {
            // 详情卡会盖住下半屏：把人放在上半截中间。
            camera.focus(scope, p, topPx, camera.viewport.height * 0.48f, minScale = 0.9f)
        }
    }

    fun fitAll() {
        val ids = focusIds
        val target = if (ids == null) model else model.copy(nodes = model.nodes.filter { it.id in ids })
        val pos = model.nodes.mapNotNull { n -> posOf(n.id)?.let { n.id to it } }.toMap()
        val bottom = if (selection == GraphSelection.None) bottomPx else camera.viewport.height * 0.48f
        camera.fit(scope, RelationGraphLayout.bounds(target, pos), topPx, bottom)
    }

    fun regenerate() {
        if (model.isEmpty) RelationGraphGenerator.start(context, workId, title) else confirmRegenerate = true
    }

    // 「只看 TA」打开、换人时，镜头对准这一小圈人。
    LaunchedEffect(focusIds) {
        if (focusIds != null) fitAll()
    }

    BackHandler(enabled = selection != GraphSelection.None || searching) {
        if (selection != GraphSelection.None) select(GraphSelection.None, false) else {
            searching = false; query = ""
        }
    }

    Box(
        Modifier
            .fillMaxSize()
            .glassBackdrop(dark),
    ) {
        when {
            !loaded -> NovelLoadingState(Modifier.align(Alignment.Center))
            model.isEmpty -> GraphEmptyState(
                running = running,
                onGenerate = { regenerate() },
                modifier = Modifier.align(Alignment.Center),
            )
            else -> RelationGraphView(
                model = model,
                positions = positions,
                camera = camera,
                dragged = dragged,
                selection = selection,
                onSelect = { select(it, false) },
                dark = dark,
                modifier = Modifier.fillMaxSize(),
                visibleKinds = kinds.takeIf { it.isNotEmpty() },
                onlyIds = focusIds,
                query = if (searching) query else "",
                fitTopPx = topPx,
                fitBottomPx = bottomPx,
                contentDescription = stringResource(R.string.novel_graph_canvas_desc),
            )
        }

        // ── 顶栏 ──
        Column(
            Modifier
                .fillMaxWidth()
                .align(Alignment.TopCenter)
                .onSizeChanged { topPx = it.height.toFloat() }
                .statusBarsPadding()
                .padding(horizontal = 10.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                GlassIconButton(
                    icon = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = stringResource(R.string.novel_graph_settings_back),
                    onClick = onBack,
                )
                Column(
                    Modifier
                        .weight(1f)
                        .padding(horizontal = 6.dp),
                ) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = style.ink,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (!model.isEmpty) {
                        Text(
                            text = stringResource(R.string.novel_graph_stats, model.nodes.size, model.edges.size),
                            style = MaterialTheme.typography.labelSmall,
                            color = style.inkSecondary,
                            maxLines = 1,
                        )
                    }
                }
                CompositionLocalProvider(LocalContentColor provides style.ink) {
                    GlassPill {
                        if (!model.isEmpty) {
                            GlassPillItem(Icons.Outlined.Search, stringResource(R.string.novel_graph_search)) {
                                searching = !searching
                                if (!searching) query = ""
                            }
                            GlassPillItem(Icons.Outlined.ZoomOutMap, stringResource(R.string.novel_graph_fit)) { fitAll() }
                        }
                        GlassPillItem(
                            Icons.Outlined.AutoAwesome,
                            stringResource(if (model.isEmpty) R.string.novel_graph_generate else R.string.novel_graph_regenerate),
                        ) { if (!running) regenerate() }
                    }
                }
            }
            AnimatedVisibility(
                visible = searching && !model.isEmpty,
                enter = fadeIn() + expandVertically(),
                exit = fadeOut() + shrinkVertically(),
            ) {
                GraphSearchBar(
                    query = query,
                    onQuery = { query = it },
                    model = model,
                    style = style,
                    dark = dark,
                    onPick = { id ->
                        searching = false
                        query = ""
                        select(GraphSelection.Person(id), true)
                    },
                )
            }
            AnimatedVisibility(
                visible = gen != null && !(model.isEmpty && running),
                enter = fadeIn() + expandVertically(),
                exit = fadeOut() + shrinkVertically(),
            ) {
                gen?.let { state ->
                    GenerationBanner(
                        state = state,
                        style = style,
                        dark = dark,
                        onRetry = { RelationGraphGenerator.start(context, workId, title) },
                        onDismiss = { RelationGraphGenerator.dismiss(workId) },
                    )
                }
            }
        }

        // ── 底部：图例，或选中后的详情卡 ──
        if (!model.isEmpty) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(horizontal = 10.dp, vertical = 10.dp),
            ) {
                AnimatedContent(
                    targetState = selection,
                    transitionSpec = {
                        (fadeIn(tween(220)) + slideInVertically(tween(260)) { it / 3 }) togetherWith
                            (fadeOut(tween(160)) + slideOutVertically(tween(200)) { it / 4 })
                    },
                    contentKey = { it::class },
                    label = "graphBottom",
                ) { sel ->
                    when (sel) {
                        GraphSelection.None -> GraphLegend(
                            model = model,
                            kinds = kinds,
                            onToggle = { k -> kinds = if (k == null) emptySet() else if (k in kinds) kinds - k else kinds + k },
                            style = style,
                            dark = dark,
                            modifier = Modifier.onSizeChanged {
                                bottomPx = it.height + with(density) {
                                    (WindowInsets.navigationBars.getBottom(this) + 20.dp.roundToPx()).toFloat()
                                }
                            },
                        )
                        is GraphSelection.Person -> model.node(sel.id)?.let { node ->
                            PersonCard(
                                node = node,
                                model = model,
                                style = style,
                                dark = dark,
                                onlyFocus = onlyFocus,
                                onToggleOnly = { onlyFocus = !onlyFocus },
                                onOpen = { select(GraphSelection.Person(it), true) },
                                onClose = { select(GraphSelection.None, false) },
                            )
                        }
                        is GraphSelection.Link -> model.edges.firstOrNull { it.key == sel.key }?.let { edge ->
                            LinkCard(
                                edge = edge,
                                model = model,
                                style = style,
                                dark = dark,
                                onOpen = { select(GraphSelection.Person(it), true) },
                                onClose = { select(GraphSelection.None, false) },
                            )
                        }
                    }
                }
            }
        }
    }

    if (confirmRegenerate) {
        AlertDialog(
            onDismissRequest = { confirmRegenerate = false },
            title = { Text(stringResource(R.string.novel_graph_regenerate_confirm_title)) },
            text = { Text(stringResource(R.string.novel_graph_regenerate_confirm_body)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmRegenerate = false
                    RelationGraphGenerator.start(context, workId, title)
                }) { Text(stringResource(R.string.novel_graph_regenerate_confirm)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmRegenerate = false }) { Text(stringResource(R.string.novel_graph_cancel)) }
            },
        )
    }
}

// ───────────────────────────── 零件 ─────────────────────────────

@Composable
private fun kindLabel(kind: RelationKind): String = stringResource(
    when (kind) {
        RelationKind.FAMILY -> R.string.novel_graph_kind_family
        RelationKind.LOVE -> R.string.novel_graph_kind_love
        RelationKind.MENTOR -> R.string.novel_graph_kind_mentor
        RelationKind.FRIEND -> R.string.novel_graph_kind_friend
        RelationKind.ALLY -> R.string.novel_graph_kind_ally
        RelationKind.SUPERIOR -> R.string.novel_graph_kind_superior
        RelationKind.RIVAL -> R.string.novel_graph_kind_rival
        RelationKind.ENEMY -> R.string.novel_graph_kind_enemy
        RelationKind.OTHER -> R.string.novel_graph_kind_other
    },
)

@Composable
private fun roleLabel(role: PersonRole): String = stringResource(
    when (role) {
        PersonRole.PROTAGONIST -> R.string.novel_graph_role_protagonist
        PersonRole.MAJOR -> R.string.novel_graph_role_major
        PersonRole.SUPPORTING -> R.string.novel_graph_role_supporting
        PersonRole.MINOR -> R.string.novel_graph_role_minor
    },
)

/** 一小段线：颜色 + 线型，和图上一模一样（图例、详情卡共用）。 */
@Composable
private fun KindSwatch(kind: RelationKind, style: GraphStyle, modifier: Modifier = Modifier) {
    val color = style.kindColor(kind)
    Canvas(modifier.size(width = 22.dp, height = 10.dp)) {
        val y = size.height / 2f
        drawLine(
            color = color,
            start = Offset(1.dp.toPx(), y),
            end = Offset(size.width - 1.dp.toPx(), y),
            strokeWidth = 2.dp.toPx(),
            cap = GraphStyle.cap(kind),
            pathEffect = GraphStyle.dash(kind, density),
        )
        if (kind.directed) {
            val tip = Offset(size.width - 0.5.dp.toPx(), y)
            val l = 5.dp.toPx()
            val w = 3.dp.toPx()
            drawPath(
                androidx.compose.ui.graphics.Path().apply {
                    moveTo(tip.x, tip.y)
                    lineTo(tip.x - l, tip.y - w)
                    lineTo(tip.x - l, tip.y + w)
                    close()
                },
                color,
            )
        }
    }
}

/** 强度 1..5：五个小点，亮几个。 */
@Composable
private fun StrengthDots(strength: Int, color: Color, style: GraphStyle) {
    Row(horizontalArrangement = Arrangement.spacedBy(2.5.dp), verticalAlignment = Alignment.CenterVertically) {
        repeat(5) { i ->
            Box(
                Modifier
                    .size(5.dp)
                    .background(if (i < strength) color else style.hairline, CircleShape),
            )
        }
    }
}

/** 人的小头像：和图上同一个玻璃球。 */
@Composable
private fun PersonAvatar(node: GraphModel.Node, style: GraphStyle, size: Int = 44) {
    Box(
        Modifier
            .size(size.dp)
            .clip(CircleShape)
            .drawBehind {
                drawCircle(
                    Brush.radialGradient(
                        0f to style.nodeTop(node.cluster),
                        1f to style.nodeBottom(node.cluster),
                        center = Offset(this.size.width * 0.32f, this.size.height * 0.28f),
                        radius = this.size.width * 0.85f,
                    ),
                )
            }
            .border(1.dp, style.nodeRim, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = node.label.firstGlyph(),
            color = style.nodeGlyph,
            fontSize = (size * 0.42f).sp,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

@Composable
private fun SmallChip(text: String, color: Color, style: GraphStyle) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelSmall,
        color = color,
        maxLines = 1,
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(color.copy(alpha = 0.12f))
            .border(0.75.dp, color.copy(alpha = 0.28f), RoundedCornerShape(50))
            .padding(horizontal = 8.dp, vertical = 2.dp),
    )
}

@Composable
private fun CloseButton(onClick: () -> Unit, style: GraphStyle) {
    Box(
        Modifier
            .size(32.dp)
            .clip(CircleShape)
            .background(style.ink.copy(alpha = 0.06f))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            Icons.Outlined.Close,
            contentDescription = stringResource(R.string.novel_graph_close),
            tint = style.inkSecondary,
            modifier = Modifier.size(18.dp),
        )
    }
}

@Composable
private fun GraphLegend(
    model: GraphModel,
    kinds: Set<RelationKind>,
    onToggle: (RelationKind?) -> Unit,
    style: GraphStyle,
    dark: Boolean,
    modifier: Modifier = Modifier,
) {
    val counts = remember(model) { model.edges.groupingBy { it.kind }.eachCount() }
    val present = RelationKind.entries.filter { (counts[it] ?: 0) > 0 }
    if (present.isEmpty()) return
    Row(
        modifier
            .fillMaxWidth()
            .glassPanel(dark, RoundedCornerShape(22.dp))
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 6.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        LegendChip(
            selected = kinds.isEmpty(),
            onClick = { onToggle(null) },
            style = style,
            accent = style.accent,
        ) {
            Text(stringResource(R.string.novel_graph_filter_clear), style = MaterialTheme.typography.labelMedium)
        }
        present.forEach { k ->
            LegendChip(
                selected = k in kinds,
                onClick = { onToggle(k) },
                style = style,
                accent = style.kindColor(k),
            ) {
                KindSwatch(k, style)
                Spacer(Modifier.width(6.dp))
                Text(kindLabel(k), style = MaterialTheme.typography.labelMedium)
                Spacer(Modifier.width(4.dp))
                Text(
                    "${counts[k] ?: 0}",
                    style = MaterialTheme.typography.labelSmall,
                    color = style.inkSecondary,
                )
            }
        }
    }
}

@Composable
private fun LegendChip(
    selected: Boolean,
    onClick: () -> Unit,
    style: GraphStyle,
    accent: Color,
    content: @Composable () -> Unit,
) {
    val shape = RoundedCornerShape(50)
    Row(
        Modifier
            .clip(shape)
            .background(if (selected) accent.copy(alpha = 0.14f) else Color.Transparent)
            .border(0.75.dp, if (selected) accent.copy(alpha = 0.5f) else Color.Transparent, shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CompositionLocalProvider(LocalContentColor provides style.ink) { content() }
    }
}

@Composable
private fun PersonCard(
    node: GraphModel.Node,
    model: GraphModel,
    style: GraphStyle,
    dark: Boolean,
    onlyFocus: Boolean,
    onToggleOnly: () -> Unit,
    onOpen: (String) -> Unit,
    onClose: () -> Unit,
) {
    val edges = remember(model, node.id) {
        model.edgesOf(node.id).sortedWith(compareByDescending<GraphModel.Edge> { it.strength }.thenBy { it.other(node.id) })
    }
    Column(
        Modifier
            .fillMaxWidth()
            .heightIn(max = 380.dp)
            .glassPanel(dark, RoundedCornerShape(24.dp), prominent = true)
            .padding(16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            PersonAvatar(node, style)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    node.label,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = style.ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(3.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    node.role?.let { SmallChip(roleLabel(it), style.accent, style) }
                    if (node.faction.isNotBlank()) SmallChip(node.faction, style.clusterColor(node.cluster), style)
                    Text(
                        stringResource(R.string.novel_graph_relations_count, node.degree),
                        style = MaterialTheme.typography.labelSmall,
                        color = style.inkSecondary,
                    )
                }
            }
            if (edges.isNotEmpty()) {
                TextButton(onClick = onToggleOnly) {
                    Text(
                        stringResource(if (onlyFocus) R.string.novel_graph_focus_exit else R.string.novel_graph_focus_one),
                        color = style.accent,
                        style = MaterialTheme.typography.labelMedium,
                    )
                }
            }
            CloseButton(onClose, style)
        }
        if (node.aliases.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            Text(
                stringResource(R.string.novel_graph_aka, node.aliases.joinToString("、")),
                style = MaterialTheme.typography.bodySmall,
                color = style.inkSecondary,
            )
        }
        if (node.summary.isNotBlank()) {
            Spacer(Modifier.height(8.dp))
            Text(node.summary, style = MaterialTheme.typography.bodyMedium, color = style.ink)
        }
        Spacer(Modifier.height(10.dp))
        Box(Modifier.fillMaxWidth().height(0.75.dp).background(style.hairline))
        Spacer(Modifier.height(4.dp))
        if (edges.isEmpty()) {
            Text(
                stringResource(R.string.novel_graph_node_no_relations),
                style = MaterialTheme.typography.bodySmall,
                color = style.inkSecondary,
                modifier = Modifier.padding(vertical = 8.dp),
            )
        }
        Column(Modifier.verticalScroll(rememberScrollState())) {
            edges.forEach { e ->
                val other = e.other(node.id)
                val color = style.kindColor(e.kind)
                Column(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .clickable { onOpen(other) }
                        .padding(horizontal = 4.dp, vertical = 8.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        KindSwatch(e.kind, style)
                        Spacer(Modifier.width(8.dp))
                        Text(
                            other,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = style.ink,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.widthIn(max = 140.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            e.type,
                            style = MaterialTheme.typography.bodySmall,
                            color = color,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        StrengthDots(e.strength, color, style)
                    }
                    val detail = e.note.ifBlank { e.evidence }
                    if (detail.isNotBlank()) {
                        Spacer(Modifier.height(3.dp))
                        Text(
                            detail,
                            style = MaterialTheme.typography.bodySmall,
                            color = style.inkSecondary,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(start = 30.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun LinkCard(
    edge: GraphModel.Edge,
    model: GraphModel,
    style: GraphStyle,
    dark: Boolean,
    onOpen: (String) -> Unit,
    onClose: () -> Unit,
) {
    val color = style.kindColor(edge.kind)
    Column(
        Modifier
            .fillMaxWidth()
            .heightIn(max = 320.dp)
            .glassPanel(dark, RoundedCornerShape(24.dp), prominent = true)
            .padding(16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            listOf(edge.from, edge.to).forEachIndexed { i, id ->
                if (i == 1) {
                    Text(
                        if (edge.directed) "→" else "↔",
                        color = color,
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.padding(horizontal = 8.dp),
                    )
                }
                Row(
                    Modifier
                        .clip(RoundedCornerShape(50))
                        .clickable { onOpen(id) }
                        .padding(end = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    model.node(id)?.let { PersonAvatar(it, style, size = 30) }
                    Spacer(Modifier.width(6.dp))
                    Text(
                        id,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = style.ink,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.widthIn(max = 96.dp),
                    )
                }
            }
            Spacer(Modifier.weight(1f))
            CloseButton(onClose, style)
        }
        Spacer(Modifier.height(12.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            KindSwatch(edge.kind, style)
            Spacer(Modifier.width(8.dp))
            SmallChip(kindLabel(edge.kind), color, style)
            Spacer(Modifier.width(8.dp))
            Text(
                edge.type,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = style.ink,
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            StrengthDots(edge.strength, color, style)
        }
        Column(Modifier.verticalScroll(rememberScrollState())) {
            if (edge.note.isNotBlank()) {
                Spacer(Modifier.height(10.dp))
                Text(edge.note, style = MaterialTheme.typography.bodyMedium, color = style.ink)
            }
            if (edge.evidence.isNotBlank()) {
                Spacer(Modifier.height(8.dp))
                Text(
                    stringResource(R.string.novel_graph_evidence, edge.evidence),
                    style = MaterialTheme.typography.bodySmall,
                    color = style.inkSecondary,
                )
            }
        }
    }
}

@Composable
private fun GraphSearchBar(
    query: String,
    onQuery: (String) -> Unit,
    model: GraphModel,
    style: GraphStyle,
    dark: Boolean,
    onPick: (String) -> Unit,
) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    val q = query.trim()
    val matches = remember(model, q) {
        if (q.isEmpty()) emptyList() else model.nodes
            .filter { n -> n.label.contains(q, true) || n.aliases.any { it.contains(q, true) } }
            .take(8)
    }
    Column(
        Modifier
            .fillMaxWidth()
            .glassPanel(dark, RoundedCornerShape(20.dp))
            .padding(horizontal = 14.dp, vertical = 10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.Search, null, tint = style.inkSecondary, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Box(Modifier.weight(1f)) {
                if (query.isEmpty()) {
                    Text(
                        stringResource(R.string.novel_graph_search_hint),
                        style = MaterialTheme.typography.bodyMedium,
                        color = style.inkSecondary,
                    )
                }
                BasicTextField(
                    value = query,
                    onValueChange = onQuery,
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyMedium.merge(TextStyle(color = style.ink)),
                    cursorBrush = SolidColor(style.accent),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(focus),
                )
            }
        }
        if (q.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            if (matches.isEmpty()) {
                Text(
                    stringResource(R.string.novel_graph_no_match),
                    style = MaterialTheme.typography.bodySmall,
                    color = style.inkSecondary,
                )
            } else {
                Row(
                    Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    matches.forEach { n ->
                        Row(
                            Modifier
                                .clip(RoundedCornerShape(50))
                                .background(style.ink.copy(alpha = 0.06f))
                                .clickable { onPick(n.id) }
                                .padding(start = 4.dp, end = 10.dp, top = 4.dp, bottom = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            PersonAvatar(n, style, size = 22)
                            Spacer(Modifier.width(6.dp))
                            Text(n.label, style = MaterialTheme.typography.labelMedium, color = style.ink)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun GenerationBanner(
    state: RelationGraphGenerator.State,
    style: GraphStyle,
    dark: Boolean,
    onRetry: () -> Unit,
    onDismiss: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .glassPanel(dark, RoundedCornerShape(20.dp))
            .padding(start = 14.dp, end = 8.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        when (state) {
            is RelationGraphGenerator.State.Running -> {
                CircularProgressIndicator(Modifier.size(18.dp), color = style.accent, strokeWidth = 2.dp)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.novel_graph_running), style = MaterialTheme.typography.bodyMedium, color = style.ink)
                    Text(stringResource(R.string.novel_graph_running_hint), style = MaterialTheme.typography.bodySmall, color = style.inkSecondary)
                }
            }
            is RelationGraphGenerator.State.Done -> {
                Icon(Icons.Outlined.TaskAlt, null, tint = style.kindColor(RelationKind.FRIEND), modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        stringResource(R.string.novel_graph_done),
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        color = style.ink,
                    )
                    if (state.summary.isNotBlank()) {
                        Text(
                            state.summary,
                            style = MaterialTheme.typography.bodySmall,
                            color = style.inkSecondary,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                CloseButton(onDismiss, style)
            }
            is RelationGraphGenerator.State.Failed -> {
                Icon(Icons.Outlined.ErrorOutline, null, tint = style.kindColor(RelationKind.ENEMY), modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(12.dp))
                Text(
                    stringResource(R.string.novel_graph_failed, state.message),
                    style = MaterialTheme.typography.bodySmall,
                    color = style.ink,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = onRetry) {
                    Text(stringResource(R.string.novel_graph_retry), color = style.accent)
                }
                CloseButton(onDismiss, style)
            }
        }
    }
}

@Composable
private fun GraphEmptyState(
    running: Boolean,
    onGenerate: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val dark = ChatColors.isDark
    val style = GraphStyle.of(dark)
    Column(
        modifier
            .padding(horizontal = 28.dp)
            .widthIn(max = 420.dp)
            .glassPanel(dark, RoundedCornerShape(28.dp), prominent = true)
            .padding(horizontal = 24.dp, vertical = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        EmptyGraphGlyph(style)
        Spacer(Modifier.height(18.dp))
        Text(
            stringResource(if (running) R.string.novel_graph_running else R.string.novel_graph_empty_title),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            color = style.ink,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            stringResource(if (running) R.string.novel_graph_running_hint else R.string.novel_graph_empty_body),
            style = MaterialTheme.typography.bodySmall,
            color = style.inkSecondary,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(20.dp))
        if (running) {
            CircularProgressIndicator(Modifier.size(26.dp), color = style.accent, strokeWidth = 2.5.dp)
        } else {
            Row(
                Modifier
                    .clip(RoundedCornerShape(50))
                    .background(style.accent)
                    .clickable(onClick = onGenerate)
                    .padding(horizontal = 20.dp, vertical = 11.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Outlined.AutoAwesome, null, tint = Color.White, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(
                    stringResource(R.string.novel_graph_generate),
                    color = Color.White,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }
}

/** 空态上的小插画：几个玻璃球连着线，颜色取自图上的配色。 */
@Composable
private fun EmptyGraphGlyph(style: GraphStyle) {
    Canvas(Modifier.size(width = 120.dp, height = 72.dp)) {
        val pts = listOf(
            Offset(size.width * 0.18f, size.height * 0.62f),
            Offset(size.width * 0.5f, size.height * 0.3f),
            Offset(size.width * 0.82f, size.height * 0.58f),
            Offset(size.width * 0.52f, size.height * 0.86f),
        )
        val links = listOf(0 to 1, 1 to 2, 1 to 3, 2 to 3)
        val kinds = listOf(RelationKind.FAMILY, RelationKind.ALLY, RelationKind.LOVE, RelationKind.ENEMY)
        links.forEachIndexed { i, (a, b) ->
            drawLine(
                style.kindColor(kinds[i]).copy(alpha = 0.8f),
                pts[a],
                pts[b],
                strokeWidth = 2.dp.toPx(),
                cap = GraphStyle.cap(kinds[i]),
                pathEffect = GraphStyle.dash(kinds[i], density),
            )
        }
        val radii = listOf(9f, 14f, 10f, 8f)
        pts.forEachIndexed { i, p ->
            val r = radii[i].dp.toPx()
            drawCircle(
                Brush.radialGradient(
                    0f to style.nodeTop(i),
                    1f to style.nodeBottom(i),
                    center = p + Offset(-r * 0.35f, -r * 0.45f),
                    radius = r * 1.7f,
                ),
                r,
                p,
            )
            drawCircle(style.nodeRim, r, p, style = Stroke(1.dp.toPx()))
        }
    }
}

/** 作品行副标题：章节数 + 关系数。 */
private fun novelWorkSubtitle(context: Context, workId: String, chapterCount: Int): String {
    val relCount = try {
        GraphStore.fromContext(context).listRelationships(workId).size
    } catch (_: Exception) {
        0
    }
    return context.getString(R.string.novel_graph_work_subtitle, chapterCount, relCount)
}
