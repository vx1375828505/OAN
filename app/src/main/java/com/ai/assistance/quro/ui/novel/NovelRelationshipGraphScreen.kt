package com.ai.assistance.quro.ui.novel

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ai.assistance.quro.R
import com.ai.assistance.quro.core.novel.NovelRepository
import com.ai.assistance.quro.core.novel.graph.GraphStore
import com.ai.assistance.quro.core.novel.graph.NovelRelationship
import com.ai.assistance.quro.ui.settings.SettingsRow
import com.ai.assistance.quro.ui.settings.SettingsScaffold
import com.ai.assistance.quro.ui.settings.SettingsSection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 小说关系图（Phase 6 关系图 v2，减量移植第 5 块）。
 *
 * ## 两级结构
 * 1. **作品列表**：`NovelRepository.loadWorks()` 的每本书一行，进入后看该书的关系图。
 *    沿用设置页 [SettingsSection]/[SettingsRow] 的 iOS 分组列表 —— 不发明新视觉语言（§0.3）。
 * 2. **关系图画布**：[RelationshipGraphCanvas]，数据来自
 *    `GraphStore.listRelationships(workId)`（人物名为天然主键，端点隐含人物）。
 *
 * ## 人物节点从哪来
 * 数据层存的是「关系」（fromName→toName），没有独立的人物表（人物档案在
 * assets 资料域）。节点 = 关系中出现的全部人名（并集），角色类别从类型文本推断。
 *
 * ## 空态
 * 无作品 → 引导去写章工具里建作品；有作品但无关系 → 画布给出单节点提示。
 */
@OptIn(ExperimentalMaterial3Api::class)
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
    NovelGraphCanvasScreen(
        workId = currentId,
        onBack = canvasBack,
    )
}

/** 书单的一行：标题和副标题（章数 + 关系数）都在后台算好。 */
private data class GraphWorkRow(val id: String, val title: String, val subtitle: String)

/** 关系图画布所在的第二级页面（自己的 TopAppBar，带作品名与统计）。 */
/** 大图默认只画度数最高的前 N 个人物，其余用「全部展开」放开。 */
private const val GRAPH_DEFAULT_NODE_LIMIT = 60

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun NovelGraphCanvasScreen(
    workId: String,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val graphStore = remember(context) { GraphStore.fromContext(context) }

    // [T-novel-ui-polish] 关系文件和书名都在后台读，读完前画布显示加载中。
    var relationships by remember(workId) { mutableStateOf<List<NovelRelationship>>(emptyList()) }
    var relLoaded by remember(workId) { mutableStateOf(false) }
    var workTitle by remember(workId) { mutableStateOf(workId) }
    LaunchedEffect(workId) {
        val (rels, title) = withContext(Dispatchers.IO) {
            val r = runCatching { graphStore.listRelationships(workId) }.getOrDefault(emptyList())
            val t = runCatching { NovelRepository.fromContext(context).findWorkAny(workId)?.title }.getOrNull()
            r to (t?.ifBlank { null } ?: workId)
        }
        relationships = rels
        workTitle = title
        relLoaded = true
    }
    var selectedId by remember(workId) { mutableStateOf<String?>(null) }
    var query by remember(workId) { mutableStateOf("") }
    var typeFilter by remember(workId) { mutableStateOf<Set<String>>(emptySet()) }
    var focusLabel by remember(workId) { mutableStateOf<String?>(null) }
    var showAll by remember(workId) { mutableStateOf(false) }
    var resetKey by remember(workId) { mutableIntStateOf(0) }


    val allTypes = remember(relationships) {
        relationships.map { it.type }.filter { it.isNotBlank() }.distinct().sorted()
    }

    // 第一层收窄：搜索 / 类型 / 「只看某人」。都落在数据层，画布只拿到可见子图。
    val matched = remember(relationships, query, typeFilter, focusLabel) {
        val q = query.trim()
        relationships.filter { rel ->
            (typeFilter.isEmpty() || rel.type in typeFilter) &&
                (
                    focusLabel == null ||
                        rel.fromName == focusLabel ||
                        rel.toName == focusLabel
                    ) &&
                (
                    q.isEmpty() ||
                        rel.fromName.contains(q, ignoreCase = true) ||
                        rel.toName.contains(q, ignoreCase = true)
                    )
        }
    }

    // 第二层抽稀：人物过多时按关系数取前 N，只留两端都在名单里的边，避免糊成一团。
    val visiblePair = remember(matched, showAll) {
        if (showAll) {
            matched to 0
        } else {
            val degree = HashMap<String, Int>()
            matched.forEach {
                degree[it.fromName] = (degree[it.fromName] ?: 0) + 1
                degree[it.toName] = (degree[it.toName] ?: 0) + 1
            }
            if (degree.size <= GRAPH_DEFAULT_NODE_LIMIT) {
                matched to 0
            } else {
                val keep = degree.entries
                    .sortedByDescending { e -> e.value }
                    .take(GRAPH_DEFAULT_NODE_LIMIT)
                    .map { e -> e.key }
                    .toSet()
                matched.filter { it.fromName in keep && it.toName in keep } to (degree.size - keep.size)
            }
        }
    }
    val visible = visiblePair.first
    val hiddenCount = visiblePair.second

    val (nodes, edges) = remember(visible) { buildGraph(visible) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = workTitle,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.novel_graph_settings_back),
                        )
                    }
                },
                colors = androidx.compose.material3.TopAppBarDefaults.topAppBarColors(
                    containerColor = NovelPageBackground,
                ),
            )
        },
        containerColor = NovelPageBackground,
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = NovelRhythm.screenHorizontalPadding, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    singleLine = true,
                    placeholder = { Text(stringResource(R.string.novel_graph_search_hint)) },
                    textStyle = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    onClick = { resetKey++ },
                    enabled = nodes.isNotEmpty(),
                ) {
                    Text(stringResource(R.string.novel_graph_reset_view))
                }
            }

            // 类型筛选：前导圆点即颜色图例，不用另开一块图例占屏幕。
            if (allTypes.size > 1) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = NovelRhythm.screenHorizontalPadding),
                ) {
                    allTypes.forEach { type ->
                        val on = type in typeFilter
                        FilterChip(
                            selected = on,
                            onClick = {
                                typeFilter = if (on) typeFilter - type else typeFilter + type
                            },
                            leadingIcon = {
                                Box(
                                    modifier = Modifier
                                        .width(8.dp)
                                        .height(8.dp)
                                        .clip(CircleShape)
                                        .background(relationshipEdgeColor(type)),
                                )
                            },
                            label = {
                                Text(type, style = MaterialTheme.typography.labelSmall)
                            },
                            modifier = Modifier.padding(end = 6.dp),
                        )
                    }
                }
            }

            // 抽稀提示与「只看某人」提示都收在这一行，不常驻。
            if (hiddenCount > 0 || focusLabel != null) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = NovelRhythm.screenHorizontalPadding),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (hiddenCount > 0 && !showAll) {
                        TextButton(onClick = { showAll = true }) {
                            Text(
                                text = stringResource(R.string.novel_graph_hidden_more, hiddenCount),
                                style = MaterialTheme.typography.labelSmall,
                            )
                        }
                    }
                    if (focusLabel != null) {
                        TextButton(onClick = { focusLabel = null }) {
                            Text(
                                text = stringResource(R.string.novel_graph_focus_exit),
                                style = MaterialTheme.typography.labelSmall,
                            )
                        }
                    }
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
            ) {
                if (!relLoaded) {
                    NovelLoadingState(modifier = Modifier.align(Alignment.Center), label = null)
                } else if (nodes.isEmpty()) {
                    Text(
                        text = stringResource(
                            if (relationships.isEmpty()) {
                                R.string.novel_graph_canvas_empty
                            } else {
                                R.string.novel_graph_no_match
                            },
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        color = NovelTextSecondary,
                        modifier = Modifier
                            .align(Alignment.Center)
                            .padding(NovelRhythm.screenHorizontalPadding),
                    )
                } else {
                    RelationshipGraphCanvas(
                        nodes = nodes,
                        edges = edges,
                        selectedId = selectedId,
                        onSelect = { selectedId = it },
                        resetKey = resetKey,
                        modifier = Modifier.fillMaxSize(),
                    )
                }

                // 顶部统计条：一本书几个人物、几条关系（§5.7 数据卡思路，简化为一行脚注）。
                Text(
                    text = stringResource(
                        R.string.novel_graph_stats,
                        nodes.size,
                        edges.size,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = NovelTextSecondary,
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(8.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(NovelCardSurface.copy(alpha = 0.9f))
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                )

                // 选中节点后的详情面板（底部卡片，仍用分组列表语言）。
                val selectedNode = nodes.firstOrNull { it.id == selectedId }
                if (selectedNode != null) {
                    val related = remember(selectedNode, visible) {
                        visible.filter {
                            it.fromName == selectedNode.label || it.toName == selectedNode.label
                        }
                    }
                    Column(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .padding(NovelRhythm.screenHorizontalPadding)
                            .clip(RoundedCornerShape(NovelRhythm.cardCornerRadius))
                            .background(NovelCardSurface)
                            .padding(12.dp),
                    ) {
                        Text(
                            text = selectedNode.label,
                            style = MaterialTheme.typography.titleMedium,
                            color = NovelTextPrimary,
                        )
                        if (selectedNode.category.isNotBlank()) {
                            Text(
                                text = selectedNode.category,
                                style = MaterialTheme.typography.labelSmall,
                                color = NovelTextSecondary,
                            )
                        }
                        Spacer(Modifier.height(4.dp))
                        TextButton(
                            onClick = {
                                focusLabel = if (focusLabel == selectedNode.label) null else selectedNode.label
                            },
                        ) {
                            Text(
                                text = stringResource(R.string.novel_graph_focus_one),
                                style = MaterialTheme.typography.labelSmall,
                            )
                        }
                        if (related.isEmpty()) {
                            Text(
                                text = stringResource(R.string.novel_graph_node_no_relations),
                                style = MaterialTheme.typography.bodySmall,
                                color = NovelTextSecondary,
                            )
                        } else {
                            related.take(8).forEach { rel ->
                                val other = if (rel.fromName == selectedNode.label) rel.toName else rel.fromName
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 2.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Box(
                                        modifier = Modifier
                                            // [T-novel-ui-polish] 留白要放在尺寸前面：以前 padding 写在 8dp 方块里面，
                                            // 圆点被挤成 0 宽看不见，和名字之间也没有空隙。
                                            .padding(end = 8.dp)
                                            .width(8.dp)
                                            .height(8.dp)
                                            .clip(CircleShape)
                                            .background(relationshipEdgeColor(rel.type)),
                                    )
                                    Text(
                                        text = stringResource(
                                            R.string.novel_graph_relation_item,
                                            other,
                                            rel.type,
                                            rel.strength,
                                        ),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = NovelTextPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            if (related.size > 8) {
                                Text(
                                    text = stringResource(R.string.novel_graph_relation_more, related.size - 8),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = NovelTextSecondary,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * 把关系表装配成图：节点 = 关系端点人名并集；边去重（同向只留一条，双向合并）。
 */
internal fun buildGraph(relationships: List<NovelRelationship>): Pair<List<GraphNode>, List<GraphEdge>> {
    // 任一端为空的记录整条丢弃：留半边会在画布上飘一个孤立节点，
    // 点开还多一条空名字的关系行。
    val usable = relationships.filter { it.fromName.isNotBlank() && it.toName.isNotBlank() }
    val names = LinkedHashSet<String>()
    usable.forEach {
        names.add(it.fromName)
        names.add(it.toName)
    }
    val degree = HashMap<String, Int>(names.size)
    usable.forEach {
        degree[it.fromName] = (degree[it.fromName] ?: 0) + 1
        degree[it.toName] = (degree[it.toName] ?: 0) + 1
    }
    val nodes = names.map { name ->
        GraphNode(
            id = name,
            label = name,
            category = usable.firstOrNull { it.fromName == name || it.toName == name }?.type.orEmpty(),
            degree = degree[name] ?: 0,
        )
    }
    // 边去重：同一对人名既可能被登记多次，也可能正反各登记一条（工具层不强制幂等）。
    // 同向重复只留首条；反向量已存在时把那条标成双向，而不是在画布上叠两条线。
    val index = HashMap<Pair<String, String>, Int>(usable.size)
    val edges = ArrayList<GraphEdge>(usable.size)
    usable.forEach { rel ->
        val key = rel.fromName to rel.toName
        if (index.containsKey(key)) return@forEach
        val reverseIndex = index[rel.toName to rel.fromName]
        if (reverseIndex != null) {
            edges[reverseIndex] = edges[reverseIndex].copy(bidirectional = true)
            return@forEach
        }
        index[key] = edges.size
        edges.add(
            GraphEdge(
                fromId = rel.fromName,
                toId = rel.toName,
                label = rel.type,
                strength = rel.strength.coerceIn(1, 5),
                bidirectional = false,
            ),
        )
    }
    return nodes to edges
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
