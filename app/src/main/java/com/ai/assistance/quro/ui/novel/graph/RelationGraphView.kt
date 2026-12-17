package com.ai.assistance.quro.ui.novel.graph

import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateDecay
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.exponentialDecay
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.PointMode
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.sp
import com.ai.assistance.quro.core.novel.graph.RelationKind
import com.ai.assistance.quro.ui.novel.graph.RelationGraphLayout.Pt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** 图上选中的东西：没有 / 一个人 / 一条关系（用 pairKey 标识）。 */
sealed interface GraphSelection {
    data object None : GraphSelection
    data class Person(val id: String) : GraphSelection
    data class Link(val key: String) : GraphSelection
}

/**
 * 镜头：屏幕坐标 = 世界坐标(dp) × density × [scale] + [offset]。
 * 页面拿着它，按钮「看全图」「对准某人」都调它。
 */
@Stable
class GraphCamera {
    var scale by mutableFloatStateOf(1f)
    var offset by mutableStateOf(Offset.Zero)
    var viewport by mutableStateOf(IntSize.Zero)
        internal set
    internal var density = 1f
    internal var job: Job? = null

    /** 已经对过一次全图（第一次出图时自动对）。 */
    var fitted = false
        internal set

    val ready: Boolean get() = viewport.width > 0 && viewport.height > 0

    private val k: Float get() = density * scale

    fun toScreen(p: Pt): Offset = Offset(p.x * k + offset.x, p.y * k + offset.y)

    internal fun zoomAbout(factor: Float, pivot: Offset) {
        val target = (scale * factor).coerceIn(GraphMetrics.MIN_SCALE, GraphMetrics.MAX_SCALE)
        val f = target / scale
        offset = pivot - (pivot - offset) * f
        scale = target
    }

    /**
     * 让 [bounds]（世界坐标 l,t,r,b）整个落在可见区里。[topPx]/[bottomPx] 是顶栏、底部卡片占掉的高度。
     */
    fun fit(scope: CoroutineScope, bounds: FloatArray?, topPx: Float, bottomPx: Float, animate: Boolean = true) {
        if (!ready || bounds == null) return
        val pad = 20f * density
        val w = viewport.width - pad * 2
        val h = viewport.height - topPx - bottomPx - pad * 2
        if (w <= 0f || h <= 0f) return
        val bw = max((bounds[2] - bounds[0]) * density, 1f)
        val bh = max((bounds[3] - bounds[1]) * density, 1f)
        val s = min(w / bw, h / bh).coerceIn(GraphMetrics.MIN_SCALE, 1.15f)
        val cx = (bounds[0] + bounds[2]) / 2f * density * s
        val cy = (bounds[1] + bounds[3]) / 2f * density * s
        val o = Offset(viewport.width / 2f - cx, topPx + pad + h / 2f - cy)
        fitted = true
        moveTo(scope, s, o, animate)
    }

    /** 把某人挪到可见区正中，缩放至少到 [minScale]。 */
    fun focus(scope: CoroutineScope, p: Pt, topPx: Float, bottomPx: Float, minScale: Float = 1f) {
        if (!ready) return
        val s = max(scale, minScale).coerceAtMost(GraphMetrics.MAX_SCALE)
        val cy = topPx + (viewport.height - topPx - bottomPx) / 2f
        val o = Offset(viewport.width / 2f - p.x * density * s, cy - p.y * density * s)
        moveTo(scope, s, o, true)
    }

    private fun moveTo(scope: CoroutineScope, s: Float, o: Offset, animate: Boolean) {
        job?.cancel()
        if (!animate) {
            scale = s; offset = o; return
        }
        val s0 = scale
        val o0 = offset
        job = scope.launch {
            animate(0f, 1f, animationSpec = tween(GraphMetrics.CAMERA_MS, easing = FastOutSlowInEasing)) { v, _ ->
                // 缩放按对数插值，镜头推拉看着匀。
                scale = (s0 * Math.pow((s / s0).toDouble(), v.toDouble()).toFloat())
                offset = Offset(o0.x + (o.x - o0.x) * v, o0.y + (o.y - o0.y) * v)
            }
        }
    }
}

/** 出图、挪位置的动画时钟。 */
private class GraphMotion {
    var now by mutableLongStateOf(0L)
    var from: Map<String, Pt> = emptyMap()
    var to: Map<String, Pt> = emptyMap()
    var moveStart = 0L
    val birth = HashMap<String, Long>()
    var until = 0L

    fun pos(id: String): Pt? {
        val t = to[id] ?: return null
        val f = from[id] ?: return t
        val p = MOVE_EASING.transform(((now - moveStart).toFloat() / GraphMetrics.MOVE_MS).coerceIn(0f, 1f))
        return Pt(f.x + (t.x - f.x) * p, f.y + (t.y - f.y) * p)
    }

    /** 人长出来的进度 0..1（带一点回弹，所以中间会略超过 1）。 */
    fun grow(id: String): Float {
        val b = birth[id] ?: return 1f
        val p = ((now - b).toFloat() / GraphMetrics.GROW_NODE_MS).coerceIn(0f, 1f)
        return if (p >= 1f) 1f else GROW_EASING.transform(p)
    }

    /** 关系线画出来的进度：两头的人都冒出来一半后开始。 */
    fun growEdge(a: String, b: String): Float {
        val start = max(birth[a] ?: Long.MIN_VALUE / 4, birth[b] ?: Long.MIN_VALUE / 4) + GraphMetrics.GROW_NODE_MS / 2
        val p = ((now - start).toFloat() / GraphMetrics.GROW_EDGE_MS).coerceIn(0f, 1f)
        return FastOutSlowInEasing.transform(p)
    }

    companion object {
        val MOVE_EASING = CubicBezierEasing(0.2f, 0f, 0f, 1f)
        val GROW_EASING = CubicBezierEasing(0.34f, 1.56f, 0.64f, 1f)
    }
}

/** 一帧里画出来的可点区域（边标签），点按时用。 */
private class HitCache {
    val labels = ArrayList<Pair<Rect, String>>()
}

/**
 * [T-novel-graph-ai] 关系图画布。
 *
 * 一指拖动平移（松手有惯性）、两指缩放、拖人挪位置、点人看详情、点关系标签看这条关系、点空白取消。
 * 选中后无关的人和线淡下去；第一次出图一个个长出来；AI 写进新关系时，老位置平滑挪到新位置，新人从旁边冒出来。
 */
@Composable
fun RelationGraphView(
    model: GraphModel,
    positions: Map<String, Pt>,
    camera: GraphCamera,
    dragged: SnapshotStateMap<String, Pt>,
    selection: GraphSelection,
    onSelect: (GraphSelection) -> Unit,
    dark: Boolean,
    modifier: Modifier = Modifier,
    /** 只显示这些大类的关系；null 为全部。 */
    visibleKinds: Set<RelationKind>? = null,
    /** 只显示这些人（「只看 TA」）；null 为全部。 */
    onlyIds: Set<String>? = null,
    /** 搜索词：命中的人高亮，其余淡下去。 */
    query: String = "",
    /** 第一次自动对全图时，顶栏、底部各让出多少像素。 */
    fitTopPx: Float = 0f,
    fitBottomPx: Float = 0f,
    contentDescription: String? = null,
) {
    val style = GraphStyle.of(dark)
    val density = LocalDensity.current
    camera.density = density.density
    val scope = rememberCoroutineScope()
    val measurer = rememberTextMeasurer(cacheSize = 256)
    val motion = remember { GraphMotion() }
    val hits = remember { HitCache() }
    val currentSelect by rememberUpdatedState(onSelect)
    val currentModel by rememberUpdatedState(model)
    val currentOnly by rememberUpdatedState(onlyIds)

    // 位置变了：从现在显示的位置平滑挪过去；新人排队长出来。
    LaunchedEffect(positions) {
        val t = withFrameMillis { it }
        val first = motion.birth.isEmpty()
        val shown = HashMap<String, Pt>()
        positions.keys.forEach { id ->
            (dragged[id] ?: motion.pos(id))?.let { shown[id] = it }
        }
        motion.now = t
        motion.from = shown
        motion.to = positions
        motion.moveStart = t
        dragged.clear()
        val fresh = model.nodes.map { it.id }.filter { it in positions && it !in motion.birth }
        if (fresh.isNotEmpty()) {
            val step = if (first) {
                min(GraphMetrics.GROW_STAGGER_MS, GraphMetrics.GROW_TOTAL_CAP_MS / fresh.size.coerceAtLeast(1))
            } else {
                min(60L, 900L / fresh.size.coerceAtLeast(1))
            }
            fresh.forEachIndexed { i, id -> motion.birth[id] = t + i * step }
        }
        val lastBirth = motion.birth.values.maxOrNull() ?: t
        motion.until = max(t + GraphMetrics.MOVE_MS, lastBirth + GraphMetrics.GROW_NODE_MS + GraphMetrics.GROW_EDGE_MS + 200)
        if (first && !camera.fitted && camera.ready && positions.isNotEmpty()) {
            camera.fit(scope, RelationGraphLayout.bounds(model, positions), fitTopPx, fitBottomPx, animate = false)
        }
        while (motion.now < motion.until) {
            withFrameMillis { motion.now = it }
        }
    }
    // 画布量好尺寸后，还没对过全图就对一次。
    LaunchedEffect(camera.viewport, positions.isNotEmpty()) {
        if (!camera.fitted && camera.ready && positions.isNotEmpty()) {
            camera.fit(scope, RelationGraphLayout.bounds(model, positions), fitTopPx, fitBottomPx, animate = false)
        }
    }

    // ── 高亮：选中的人和 TA 的邻居 / 选中的关系两头 / 搜索命中 ──
    val focus: Set<String>? = remember(model, selection, query) {
        when (selection) {
            is GraphSelection.Person -> model.neighbors(selection.id) + selection.id
            is GraphSelection.Link -> model.edges.firstOrNull { it.key == selection.key }?.let { setOf(it.from, it.to) }
            GraphSelection.None -> {
                val q = query.trim()
                if (q.isEmpty()) null else model.nodes
                    .filter { n -> n.label.contains(q, true) || n.aliases.any { it.contains(q, true) } }
                    .map { it.id }.toSet()
            }
        }
    }
    val focusProgress by animateFloatAsState(
        targetValue = if (focus != null) 1f else 0f,
        animationSpec = tween(GraphMetrics.SELECT_MS),
        label = "graphFocus",
    )
    val selectedId = (selection as? GraphSelection.Person)?.id
    val selectedKey = (selection as? GraphSelection.Link)?.key

    // ── 文字排版缓存 ──
    val nameLayouts = remember(model, dark, density) {
        model.nodes.associate { n ->
            n.id to measurer.measure(
                text = n.label,
                style = TextStyle(
                    color = style.nameText,
                    fontSize = (if (n.rank >= 3) GraphMetrics.NAME_SIZE_LEAD else GraphMetrics.NAME_SIZE).sp,
                    fontWeight = if (n.rank >= 2) FontWeight.SemiBold else FontWeight.Medium,
                ),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
    val glyphLayouts = remember(model, density) {
        model.nodes.associate { n ->
            val r = GraphMetrics.nodeRadius(n.rank, n.degree)
            n.id to measurer.measure(
                text = n.label.firstGlyph(),
                style = TextStyle(
                    color = Color.White,
                    fontSize = (r * GraphMetrics.GLYPH_RATIO).sp,
                    fontWeight = FontWeight.SemiBold,
                ),
                maxLines = 1,
            )
        }
    }
    val clusterLayouts = remember(model, dark, density) {
        model.clusters.associate { c ->
            c.index to c.name.takeIf { it.isNotBlank() }?.let {
                measurer.measure(
                    text = it,
                    style = TextStyle(
                        color = style.clusterLabel(c.index),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = 1.2.sp,
                    ),
                    maxLines = 1,
                )
            }
        }
    }
    val edgeLabelLayouts = remember(model, dark, density) {
        model.edges.associate { e ->
            e.key to measurer.measure(
                text = e.type.take(8),
                style = TextStyle(
                    color = style.kindColor(e.kind),
                    fontSize = GraphMetrics.EDGE_LABEL_SIZE.sp,
                    fontWeight = FontWeight.Medium,
                ),
                maxLines = 1,
            )
        }
    }

    fun nodeVisible(id: String): Boolean = currentOnly?.contains(id) ?: true

    Canvas(
        modifier
            .onSizeChanged { camera.viewport = it }
            .semantics { if (contentDescription != null) this.contentDescription = contentDescription }
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    camera.job?.cancel()
                    val tracker = VelocityTracker()
                    tracker.addPosition(down.uptimeMillis, down.position)
                    val m = currentModel
                    val grabbed = hitNode(m, motion, dragged, camera, down.position, density.density) { nodeVisible(it) }
                    var moved = false
                    var multi = false
                    var travelled = 0f
                    do {
                        val event = awaitPointerEvent()
                        val pressed = event.changes.filter { it.pressed }
                        if (pressed.size >= 2) {
                            multi = true
                            moved = true
                            val zoom = event.calculateZoom()
                            val pan = event.calculatePan()
                            val centroid = event.calculateCentroid(useCurrent = true)
                            if (centroid != Offset.Unspecified && zoom != 1f) camera.zoomAbout(zoom, centroid)
                            camera.offset += pan
                            event.changes.forEach { it.consume() }
                        } else if (pressed.size == 1 && !multi) {
                            val c = pressed[0]
                            val delta = c.positionChange()
                            if (!moved) {
                                travelled += delta.getDistance()
                                if (travelled > viewConfiguration.touchSlop) moved = true
                            }
                            if (moved) {
                                if (grabbed != null) {
                                    val k = density.density * camera.scale
                                    val cur = dragged[grabbed] ?: motion.pos(grabbed)
                                    if (cur != null) dragged[grabbed] = Pt(cur.x + delta.x / k, cur.y + delta.y / k)
                                } else {
                                    camera.offset += delta
                                }
                                tracker.addPosition(c.uptimeMillis, c.position)
                                c.consume()
                            }
                        }
                    } while (event.changes.any { it.pressed })

                    if (!moved) {
                        // 点按：人 > 关系标签 > 空白
                        val label = hits.labels.firstOrNull { it.first.contains(down.position) }?.second
                        currentSelect(
                            when {
                                grabbed != null -> GraphSelection.Person(grabbed)
                                label != null -> GraphSelection.Link(label)
                                else -> GraphSelection.None
                            },
                        )
                    } else if (!multi && grabbed == null) {
                        val v = tracker.calculateVelocity()
                        val speed = hypot(v.x, v.y)
                        if (speed > 120f) {
                            val dir = Offset(v.x / speed, v.y / speed)
                            val start = camera.offset
                            camera.job = scope.launch {
                                AnimationState(initialValue = 0f, initialVelocity = speed)
                                    .animateDecay(exponentialDecay(frictionMultiplier = GraphMetrics.FLING_FRICTION)) {
                                        camera.offset = start + dir * value
                                    }
                            }
                        }
                    }
                }
            },
    ) {
        motion.now // 读一下，让动画帧触发重画
        val k = density.density * camera.scale
        val off = camera.offset
        val fp = focusProgress
        hits.labels.clear()

        fun screen(p: Pt) = Offset(p.x * k + off.x, p.y * k + off.y)
        fun posOf(id: String): Pt? = dragged[id] ?: motion.pos(id)
        fun nodeAlpha(id: String): Float {
            val inFocus = focus == null || id in focus
            return if (inFocus) 1f else 1f - (1f - GraphMetrics.DIM_ALPHA) * fp
        }

        drawGrid(style, k, off)

        // ── 簇的光晕 ──
        if (model.clusters.size >= 2 && model.edges.isNotEmpty()) {
            model.clusters.forEach { c ->
                val pts = c.members.filter { nodeVisible(it) }.mapNotNull { id ->
                    posOf(id)?.let { p -> Triple(id, screen(p), model.node(id)) }
                }
                if (pts.size < 2) return@forEach
                var cx = 0f; var cy = 0f
                pts.forEach { cx += it.second.x; cy += it.second.y }
                cx /= pts.size; cy /= pts.size
                var r = 0f
                var grow = 0f
                pts.forEach { (id, p, n) ->
                    val rr = n?.let { GraphMetrics.nodeRadius(it.rank, it.degree) } ?: GraphMetrics.BASE_RADIUS
                    r = max(r, hypot(p.x - cx, p.y - cy) + (rr + 26f) * k)
                    grow += motion.grow(id).coerceIn(0f, 1f)
                }
                grow /= pts.size
                val a = grow * (1f - 0.75f * fp)
                if (a <= 0.01f) return@forEach
                val center = Offset(cx, cy)
                val halo = style.clusterHalo(c.index)
                drawCircle(
                    brush = Brush.radialGradient(
                        0f to halo.copy(alpha = halo.alpha * a),
                        0.7f to halo.copy(alpha = halo.alpha * 0.7f * a),
                        1f to halo.copy(alpha = 0f),
                        center = center,
                        radius = r,
                    ),
                    radius = r,
                    center = center,
                )
                val label = clusterLayouts[c.index]
                if (label != null && camera.scale >= 0.4f) {
                    drawText(
                        label,
                        topLeft = Offset(cx - label.size.width / 2f, cy - r * 0.86f - label.size.height / 2f),
                        alpha = 0.9f * a,
                    )
                }
            }
        }

        // ── 关系线 ──
        val baseAlpha = style.edgeAlpha(model.edges.size)
        val edgeGeo = HashMap<String, EdgeGeo>()
        model.edges.forEach { e ->
            if (!nodeVisible(e.from) || !nodeVisible(e.to)) return@forEach
            if (visibleKinds != null && e.kind !in visibleKinds) return@forEach
            val pa = posOf(e.from) ?: return@forEach
            val pb = posOf(e.to) ?: return@forEach
            val na = model.node(e.from) ?: return@forEach
            val nb = model.node(e.to) ?: return@forEach
            val geo = edgeGeometry(
                screen(pa), screen(pb),
                GraphMetrics.nodeRadius(na.rank, na.degree) * k * motion.grow(e.from).coerceAtLeast(0f),
                GraphMetrics.nodeRadius(nb.rank, nb.degree) * k * motion.grow(e.to).coerceAtLeast(0f),
                sign = if (e.from < e.to) 1f else -1f,
                arrowGap = if (e.directed) 1.5f * density.density else 0f,
            ) ?: return@forEach
            edgeGeo[e.key] = geo
            val grow = motion.growEdge(e.from, e.to)
            if (grow <= 0f) return@forEach
            val highlighted = when {
                selectedKey != null -> e.key == selectedKey
                selectedId != null -> e.touches(selectedId)
                focus != null -> e.from in focus && e.to in focus
                else -> false
            }
            val alpha = if (highlighted) baseAlpha + (1f - baseAlpha) * fp else baseAlpha * (1f - (1f - GraphMetrics.DIM_ALPHA) * fp)
            val color = style.kindColor(e.kind)
            val width = GraphMetrics.edgeWidth(e.strength) * density.density * sqrt(camera.scale).coerceIn(0.7f, 1.5f) *
                (if (highlighted) 1f + 0.35f * fp else 1f)
            var path = geo.path
            if (grow < 1f) {
                val measure = PathMeasure().apply { setPath(geo.path, false) }
                val seg = Path()
                measure.getSegment(0f, measure.length * grow, seg, true)
                path = seg
            }
            if (highlighted && fp > 0f) {
                drawPath(path, color.copy(alpha = 0.16f * fp), style = Stroke(width = width * 4f, cap = StrokeCap.Round))
            }
            drawPath(
                path,
                color.copy(alpha = alpha),
                style = Stroke(
                    width = width,
                    cap = GraphStyle.cap(e.kind),
                    pathEffect = GraphStyle.dash(e.kind, density.density * sqrt(camera.scale).coerceIn(0.7f, 1.4f)),
                ),
            )
            if (e.directed && grow >= 1f) {
                drawArrow(geo, color.copy(alpha = alpha), density.density * sqrt(camera.scale).coerceIn(0.7f, 1.4f))
            }
        }

        // ── 人 ──
        val occupied = ArrayList<Rect>()
        val vw = size.width
        val vh = size.height
        val margin = 80f * density.density
        val drawOrder = model.nodes.asReversed() // 主角最后画，压在最上面
        val nameJobs = ArrayList<() -> Unit>()
        drawOrder.forEach { n ->
            if (!nodeVisible(n.id)) return@forEach
            val p = posOf(n.id) ?: return@forEach
            val c = screen(p)
            val g = motion.grow(n.id)
            if (g <= 0f) return@forEach
            val r = GraphMetrics.nodeRadius(n.rank, n.degree) * k * g
            if (c.x < -margin - r || c.x > vw + margin + r || c.y < -margin - r || c.y > vh + margin + r) return@forEach
            var a = nodeAlpha(n.id) * g.coerceIn(0f, 1f)
            if (visibleKinds != null && n.id != selectedId &&
                model.edges.none { it.touches(n.id) && it.kind in visibleKinds }
            ) {
                a *= 0.35f
            }
            drawNode(style, n, c, r, a, n.id == selectedId, fp, glyphLayouts[n.id], k, density.density)
            occupied.add(Rect(c.x - r, c.y - r, c.x + r, c.y + r))

            val lead = n.rank >= 2
            val near = focus != null && n.id in focus
            val showName = camera.scale >= GraphMetrics.NAME_MIN_SCALE || lead || near
            val layout = nameLayouts[n.id]
            if (showName && layout != null) {
                val f = camera.scale.coerceIn(0.85f, 1.2f)
                val w = (layout.size.width + 12f * density.density) * f
                val h = (layout.size.height + 4f * density.density) * f
                val top = c.y + r + 4f * density.density
                val rect = Rect(c.x - w / 2f, top, c.x + w / 2f, top + h)
                occupied.add(rect)
                nameJobs.add { drawName(style, layout, rect, f, a) }
            }
        }
        nameJobs.forEach { it() }

        // ── 关系标签：不压人、不互相压 ──
        val labelCandidates = model.edges.filter { e ->
            e.key in edgeGeo && motion.growEdge(e.from, e.to) >= 1f && (
                camera.scale >= GraphMetrics.EDGE_LABEL_MIN_SCALE ||
                    (selectedId != null && e.touches(selectedId)) || e.key == selectedKey
                ) && (focus == null || fp < 0.5f || (e.from in focus && e.to in focus))
        }.sortedWith(
            compareByDescending<GraphModel.Edge> { e -> e.key == selectedKey || (selectedId != null && e.touches(selectedId)) }
                .thenByDescending { it.strength },
        ).take(GraphMetrics.EDGE_LABEL_MAX)
        val f = camera.scale.coerceIn(0.85f, 1.15f)
        labelCandidates.forEach { e ->
            val geo = edgeGeo[e.key] ?: return@forEach
            val layout = edgeLabelLayouts[e.key] ?: return@forEach
            val padH = GraphMetrics.EDGE_LABEL_PAD_H * density.density
            val padV = GraphMetrics.EDGE_LABEL_PAD_V * density.density
            val w = (layout.size.width + padH * 2) * f
            val h = (layout.size.height + padV * 2) * f
            val mid = geo.mid
            if (mid.x < -w || mid.x > vw + w || mid.y < -h || mid.y > vh + h) return@forEach
            val rect = Rect(mid.x - w / 2f, mid.y - h / 2f, mid.x + w / 2f, mid.y + h / 2f)
            val inflated = rect.inflate(2f * density.density)
            if (occupied.any { it.overlaps(inflated) }) return@forEach
            occupied.add(rect)
            val highlighted = e.key == selectedKey || (selectedId != null && e.touches(selectedId))
            val alpha = if (highlighted || focus == null) 1f else 1f - (1f - GraphMetrics.DIM_ALPHA) * fp
            drawEdgeLabel(style, e.kind, layout, rect, f, alpha, highlighted, density.density)
            hits.labels.add(rect.inflate(6f * density.density) to e.key)
        }
    }
}

// ─────────────────────────────── 画法 ───────────────────────────────

private class EdgeGeo(val path: Path, val end: Offset, val tangent: Offset, val mid: Offset)

/** 一条略弯的二次曲线，两头收在圆边上。 */
private fun edgeGeometry(a: Offset, b: Offset, ra: Float, rb: Float, sign: Float, arrowGap: Float): EdgeGeo? {
    val dx = b.x - a.x
    val dy = b.y - a.y
    val len = hypot(dx, dy)
    if (len < ra + rb + 2f) return null
    val nx = -dy / len
    val ny = dx / len
    val bend = GraphMetrics.CURVATURE * len * sign
    val ctrl = Offset((a.x + b.x) / 2f + nx * bend, (a.y + b.y) / 2f + ny * bend)
    val sa = unit(ctrl - a)
    val sb = unit(ctrl - b)
    val start = a + sa * ra
    val end = b + sb * (rb + arrowGap)
    val path = Path().apply {
        moveTo(start.x, start.y)
        quadraticTo(ctrl.x, ctrl.y, end.x, end.y)
    }
    val mid = Offset(
        0.25f * start.x + 0.5f * ctrl.x + 0.25f * end.x,
        0.25f * start.y + 0.5f * ctrl.y + 0.25f * end.y,
    )
    return EdgeGeo(path, end, unit(end - ctrl), mid)
}

private fun unit(o: Offset): Offset {
    val d = o.getDistance()
    return if (d < 0.0001f) Offset(1f, 0f) else o / d
}

private fun DrawScope.drawArrow(geo: EdgeGeo, color: Color, unitPx: Float) {
    val l = GraphMetrics.ARROW_LENGTH * unitPx
    val w = GraphMetrics.ARROW_WIDTH * unitPx / 2f
    val t = geo.tangent
    val n = Offset(-t.y, t.x)
    val tip = geo.end
    val base = tip - t * l
    val path = Path().apply {
        moveTo(tip.x, tip.y)
        lineTo(base.x + n.x * w, base.y + n.y * w)
        quadraticTo(base.x + t.x * l * 0.25f, base.y + t.y * l * 0.25f, base.x - n.x * w, base.y - n.y * w)
        close()
    }
    drawPath(path, color)
}

private fun DrawScope.drawGrid(style: GraphStyle, k: Float, off: Offset) {
    var step = 28f * k
    val minStep = 16f * density
    while (step < minStep) step *= 2f
    val cols = (size.width / step).toInt() + 2
    val rows = (size.height / step).toInt() + 2
    if (cols * rows > 3000) return
    val x0 = ((off.x % step) + step) % step
    val y0 = ((off.y % step) + step) % step
    val pts = ArrayList<Offset>(cols * rows)
    for (i in 0 until cols) for (j in 0 until rows) pts.add(Offset(x0 + i * step, y0 + j * step))
    drawPoints(pts, PointMode.Points, style.gridDot, strokeWidth = 2f * density, cap = StrokeCap.Round)
}

private fun DrawScope.drawNode(
    style: GraphStyle,
    n: GraphModel.Node,
    c: Offset,
    r: Float,
    alpha: Float,
    selected: Boolean,
    focusProgress: Float,
    glyph: TextLayoutResult?,
    k: Float,
    dp: Float,
) {
    if (r <= 0.5f || alpha <= 0.01f) return
    // 软阴影：三层淡圈往下错一点，假装模糊。
    val shadowY = 2.5f * dp
    drawCircle(style.nodeShadow.copy(alpha = style.nodeShadow.alpha * 0.35f * alpha), r + 4f * dp, c + Offset(0f, shadowY + 1f * dp))
    drawCircle(style.nodeShadow.copy(alpha = style.nodeShadow.alpha * 0.55f * alpha), r + 2f * dp, c + Offset(0f, shadowY))
    drawCircle(style.nodeShadow.copy(alpha = style.nodeShadow.alpha * alpha), r + 0.5f * dp, c + Offset(0f, shadowY * 0.6f))

    // 主角：外面一圈主题色的光和环。
    if (n.rank >= 3) {
        drawCircle(
            brush = Brush.radialGradient(
                0.6f to style.protagonistRing.copy(alpha = 0.22f * alpha),
                1f to style.protagonistRing.copy(alpha = 0f),
                center = c,
                radius = r + 16f * dp,
            ),
            radius = r + 16f * dp,
            center = c,
        )
        drawCircle(
            style.protagonistRing.copy(alpha = 0.9f * alpha),
            r + 4.5f * dp,
            c,
            style = Stroke(GraphMetrics.PROTAGONIST_RING * dp),
        )
    }
    if (selected) {
        drawCircle(style.accent.copy(alpha = 0.18f * focusProgress * alpha), r + 11f * dp, c)
        drawCircle(style.accent.copy(alpha = focusProgress * alpha), r + 7f * dp, c, style = Stroke(2f * dp))
    }

    // 玻璃球：簇色径向渐变 + 白边 + 顶部高光弧。
    drawCircle(
        brush = Brush.radialGradient(
            0f to style.nodeTop(n.cluster),
            1f to style.nodeBottom(n.cluster),
            center = c + Offset(-r * 0.35f, -r * 0.45f),
            radius = r * 1.7f,
        ),
        radius = r,
        center = c,
        alpha = alpha,
    )
    drawCircle(style.nodeRim.copy(alpha = style.nodeRim.alpha * alpha), r, c, style = Stroke(1.2f * dp))
    val inset = r * 0.22f
    drawArc(
        color = Color.White.copy(alpha = 0.45f * alpha),
        startAngle = 205f,
        sweepAngle = 85f,
        useCenter = false,
        topLeft = Offset(c.x - r + inset, c.y - r + inset),
        size = Size((r - inset) * 2f, (r - inset) * 2f),
        style = Stroke(width = max(1.2f * dp, r * 0.08f), cap = StrokeCap.Round),
    )

    // 名字首字。
    if (glyph != null) {
        val f = (k / dp).coerceAtLeast(0.01f) * (r / (GraphMetrics.nodeRadius(n.rank, n.degree) * k)) / fontScale
        scale(f, pivot = c) {
            drawText(
                glyph,
                topLeft = Offset(c.x - glyph.size.width / 2f, c.y - glyph.size.height / 2f),
                alpha = alpha,
            )
        }
    }
}

private fun DrawScope.drawName(style: GraphStyle, layout: TextLayoutResult, rect: Rect, f: Float, alpha: Float) {
    val radius = CornerRadius(rect.height / 2f)
    drawRoundRect(style.nameFill.copy(alpha = style.nameFill.alpha * alpha), rect.topLeft, rect.size, radius)
    drawRoundRect(style.hairline.copy(alpha = style.hairline.alpha * alpha), rect.topLeft, rect.size, radius, style = Stroke(0.75f * density))
    val center = rect.center
    scale(f, pivot = center) {
        drawText(layout, topLeft = Offset(center.x - layout.size.width / 2f, center.y - layout.size.height / 2f), alpha = alpha)
    }
}

private fun DrawScope.drawEdgeLabel(
    style: GraphStyle,
    kind: RelationKind,
    layout: TextLayoutResult,
    rect: Rect,
    f: Float,
    alpha: Float,
    highlighted: Boolean,
    dp: Float,
) {
    val radius = CornerRadius(rect.height / 2f)
    val color = style.kindColor(kind)
    drawRoundRect(style.edgeLabelFill.copy(alpha = style.edgeLabelFill.alpha * alpha), rect.topLeft, rect.size, radius)
    drawRoundRect(
        color.copy(alpha = (if (highlighted) 0.75f else 0.35f) * alpha),
        rect.topLeft,
        rect.size,
        radius,
        style = Stroke(if (highlighted) 1.2f * dp else 0.8f * dp),
    )
    val center = rect.center
    scale(f, pivot = center) {
        drawText(layout, topLeft = Offset(center.x - layout.size.width / 2f, center.y - layout.size.height / 2f), alpha = alpha)
    }
}

/** 点到了谁：在圆内，或离圆心不到 22dp（小圆也好点）。离得最近的那个。 */
private fun hitNode(
    model: GraphModel,
    motion: GraphMotion,
    dragged: Map<String, Pt>,
    camera: GraphCamera,
    at: Offset,
    dp: Float,
    visible: (String) -> Boolean,
): String? {
    var best: String? = null
    var bestD = Float.MAX_VALUE
    val k = dp * camera.scale
    model.nodes.forEach { n ->
        if (!visible(n.id)) return@forEach
        val p = dragged[n.id] ?: motion.pos(n.id) ?: return@forEach
        val c = camera.toScreen(p)
        val d = hypot(c.x - at.x, c.y - at.y)
        val reach = max(GraphMetrics.nodeRadius(n.rank, n.degree) * k, 22f * dp)
        if (d <= reach && d < bestD) {
            best = n.id; bestD = d
        }
    }
    return best
}

/** 名字的第一个字（照顾一下代理对和「·」开头的名字）。 */
internal fun String.firstGlyph(): String {
    val s = trim().trimStart('·', '•', '-', '_', '「', '《', '(', '（')
    if (s.isEmpty()) return "?"
    val cp = s.codePointAt(0)
    return String(Character.toChars(cp)).uppercase()
}
