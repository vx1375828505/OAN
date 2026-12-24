package com.ai.assistance.quro.ui.navigation

import dev.chrisbanes.haze.hazeEffect
import dev.chrisbanes.haze.hazeSource
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.ai.assistance.quro.ui.theme.ChatColors
import com.ai.assistance.quro.ui.theme.GlassTokens
import com.ai.assistance.quro.ui.theme.glassBackdrop
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * [T-phone-home] 手机首页 = 主会话（设计参考 Codex Host 手机端，Kotlin 重写，没有搬代码）。
 *
 * 打开 App 直接是一段对话，输入框在下面；会话列表（含子代理会话树）、书架、协作动态、
 * 设置这些入口收进左侧抽屉。抽屉盖在对话上面，对话本身不挪：
 * - 宽度 min(320dp, 屏宽 86%)，右侧两个角 28dp 圆角，外阴影 + 内侧一道高光；
 * - 背后对话压一层 12% 的黑（深色 32%），跟着抽屉拉开的程度淡入；
 * - 弹簧：刚度 400、临界阻尼（Codex Host 抽屉同款手感），系统「减少动画」时直接到位；
 * - 手势：对话上横着往右划 16dp 起算（竖着滑、往左滑都让给内容），抽屉跟手；
 *   抽屉或遮罩上往左划关；点遮罩关；返回键先关抽屉。
 *
 * 平板（两栏）不走这里，仍是原来的左右分栏。
 */
@Stable
class PhoneDrawerController internal constructor(
    private val openState: () -> Boolean,
    private val setOpen: (Boolean) -> Unit,
) {
    val isOpen: Boolean get() = openState()
    fun open() = setOpen(true)
    fun close() = setOpen(false)
    fun toggle() = setOpen(!openState())
}

/** 非空 = 当前在手机抽屉布局里（会话列表画成抽屉样式，对话左上角是抽屉按钮）。 */
val LocalPhoneDrawer = staticCompositionLocalOf<PhoneDrawerController?> { null }

/**
 * 启动时该打开哪段对话：AppNavigation 的启动偏好（自动 / 上次 / 新对话 / 主页）在手机上
 * 不再推一个新页面，而是交给首页的抽屉外壳；「主页」= 新对话 + 抽屉打开。
 */
object PhoneHome {
    data class Launch(val token: Long, val sessionId: String?, val openDrawer: Boolean)

    private val _launch = MutableStateFlow<Launch?>(null)
    val launch: StateFlow<Launch?> = _launch

    private var counter = 0L

    fun resolve(sessionId: String?, openDrawer: Boolean) {
        counter += 1
        _launch.value = Launch(counter, sessionId, openDrawer)
    }

    /** 新的 Activity 开始前清掉上一次的结果，免得先闪一下旧对话。 */
    fun reset() {
        _launch.value = null
    }

    /** Routes.chat(id) → id；不是对话路由返回 null。 */
    fun sessionIdOfRoute(route: String?): String? =
        route?.takeIf { it.startsWith("chat/") }?.removePrefix("chat/")?.takeIf { it.isNotBlank() }
}

/** 抽屉宽度：min(320dp, 86%)，照 Codex Host。 */
internal fun phoneDrawerWidthDp(windowWidthDp: Float): Float = minOf(320f, (windowWidthDp * 0.86f))

/** 松手后开还是关：甩得够快按方向，否则看拉开过半没有。 */
internal fun settleOpen(fraction: Float, velocityPxPerSec: Float, flingThresholdPx: Float): Boolean = when {
    velocityPxPerSec > flingThresholdPx -> true
    velocityPxPerSec < -flingThresholdPx -> false
    else -> fraction >= 0.5f
}

@Composable
internal fun PhoneDrawerShell(
    initialSessionId: String?,
    /** 是否等启动偏好的结果（只有首页那一份等，深链推进来的直接开）。 */
    awaitLaunch: Boolean,
    newDraft: () -> String,
    listPane: @Composable (selectedSessionId: String?, draftPlaceholderId: String?, onSessionSelected: (String) -> Unit) -> Unit,
    detailPane: @Composable (
        sessionId: String,
        onBack: () -> Unit,
        onNewChatInPane: () -> Unit,
        onMoveToInPane: (String) -> Unit,
        onToggleSidebar: (() -> Unit)?,
        sidebarCollapsed: Boolean,
    ) -> Unit,
) {
    var current by rememberSaveable { mutableStateOf(initialSessionId) }
    var drawerOpen by rememberSaveable { mutableStateOf(false) }
    var handledLaunch by rememberSaveable { mutableLongStateOf(0L) }

    if (awaitLaunch && initialSessionId == null) {
        val launch by PhoneHome.launch.collectAsState()
        LaunchedEffect(launch?.token) {
            val l = launch ?: return@LaunchedEffect
            if (l.token == handledLaunch) return@LaunchedEffect
            handledLaunch = l.token
            current = l.sessionId ?: current ?: newDraft()
            if (l.openDrawer) drawerOpen = true
        }
        // 启动偏好读库最多等 3 秒；万一一直没结果，开一段新对话，不让首页空着。
        LaunchedEffect(Unit) {
            if (current == null) {
                kotlinx.coroutines.delay(3_000)
                if (current == null) {
                    current = newDraft()
                    drawerOpen = true
                }
            }
        }
    } else {
        LaunchedEffect(Unit) { if (current == null) current = newDraft() }
    }

    val dark = ChatColors.isDark
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val reduceMotion = rememberReduceMotion()
    // [T-glass-blur] Android 12+ 抽屉背后真模糊（对话糊开透出来）；老机器 / 关掉时还是原来的玻璃底。
    val blurOn = com.ai.assistance.quro.ui.theme.rememberGlassBlurEnabled()
    val haze = dev.chrisbanes.haze.rememberHazeState(blurEnabled = blurOn)

    BoxWithConstraints(Modifier.fillMaxSize().glassBackdrop(dark)) {
        val drawerWidth = phoneDrawerWidthDp(maxWidth.value).dp
        val widthPx = with(density) { drawerWidth.toPx() }
        // 0 = 全开，-widthPx = 全关。
        val offset = remember { Animatable(if (drawerOpen) 0f else -widthPx) }
        LaunchedEffect(widthPx) { offset.updateBounds(-widthPx, 0f) }
        val springSpec = remember { spring<Float>(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = 400f) }

        fun animateTo(open: Boolean, velocity: Float = 0f) {
            drawerOpen = open
            scope.launch {
                val target = if (open) 0f else -widthPx
                if (reduceMotion) offset.snapTo(target) else offset.animateTo(target, springSpec, velocity)
            }
        }
        LaunchedEffect(drawerOpen, widthPx) {
            val target = if (drawerOpen) 0f else -widthPx
            if (!offset.isRunning && offset.value != target) {
                if (reduceMotion) offset.snapTo(target) else offset.animateTo(target, springSpec)
            }
        }

        val latestAnimate = rememberUpdatedState<(Boolean) -> Unit> { open -> animateTo(open) }
        val controller = remember {
            PhoneDrawerController(openState = { drawerOpen }, setOpen = { latestAnimate.value(it) })
        }
        // Read the offset only where it is drawn (offset/drawBehind lambdas) or
        // through derivedStateOf, so a drawer drag never recomposes the chat.
        val drawerVisible by remember(widthPx) { derivedStateOf { offset.value > -widthPx + 0.5f } }
        fun fractionNow(): Float = if (widthPx > 0f) ((offset.value + widthPx) / widthPx).coerceIn(0f, 1f) else 0f
        val openDrawer = remember { { latestAnimate.value(true) } }
        val toggleDrawer = remember { { latestAnimate.value(!drawerOpen) } }
        val newChatInPane = remember { { current = newDraft() } }
        val moveToInPane = remember { { target: String -> current = target } }
        val flingThreshold = with(density) { 400.dp.toPx() }
        val claimPx = with(density) { 16.dp.toPx() }
        val rejectPx = with(density) { 12.dp.toPx() }

        BackHandler(enabled = drawerOpen) { animateTo(false) }

        CompositionLocalProvider(LocalPhoneDrawer provides controller) {
            // 对话层：横着往右划拉出抽屉。
            Box(
                Modifier
                    .fillMaxSize()
                    // 模糊的取景要带上页面底（柔光），不然抽屉后面只糊到对话字。
                    .then(if (blurOn) Modifier.hazeSource(haze).glassBackdrop(dark) else Modifier)
                    .pointerInput(widthPx) {
                        drawerDragGestures(
                            opening = true,
                            claimPx = claimPx,
                            rejectPx = rejectPx,
                            enabled = { !drawerOpen && !offset.isRunning },
                            onDrag = { dx -> scope.launch { offset.snapTo((offset.value + dx).coerceIn(-widthPx, 0f)) } },
                            onEnd = { v ->
                                val f = (offset.value + widthPx) / widthPx
                                animateTo(settleOpen(f, v, flingThreshold), v)
                            },
                        )
                    },
            ) {
                val sessionId = current
                if (sessionId != null) {
                    AnimatedContent(
                        targetState = sessionId,
                        transitionSpec = { fadeIn(tween(if (reduceMotion) 0 else 190)) togetherWith fadeOut(tween(if (reduceMotion) 0 else 130)) },
                        label = "phoneHomeChat",
                    ) { id ->
                        detailPane(id, openDrawer, newChatInPane, moveToInPane, toggleDrawer, !drawerOpen)
                    }
                }
            }

            // 遮罩 + 抽屉（拉开一点才画，关着的时候零开销）。
            if (drawerVisible || drawerOpen) {
                val scrimMax = if (dark) 0.32f else 0.12f
                Box(
                    Modifier
                        .fillMaxSize()
                        .drawBehind { drawRect(Color.Black.copy(alpha = scrimMax * fractionNow())) }
                        .pointerInput(widthPx) {
                            drawerDragGestures(
                                opening = false,
                                claimPx = claimPx,
                                rejectPx = rejectPx,
                                enabled = { true },
                                onDrag = { dx -> scope.launch { offset.snapTo((offset.value + dx).coerceIn(-widthPx, 0f)) } },
                                onEnd = { v ->
                                    val f = (offset.value + widthPx) / widthPx
                                    animateTo(settleOpen(f, v, flingThreshold), v)
                                },
                                onTap = { animateTo(false) },
                            )
                        },
                )
                val shape = RoundedCornerShape(topEnd = 28.dp, bottomEnd = 28.dp)
                Box(
                    Modifier
                        .fillMaxHeight()
                        .width(drawerWidth)
                        .offset { IntOffset(offset.value.roundToInt(), 0) }
                        .shadow(18.dp, shape, ambientColor = GlassTokens.shadow(dark), spotColor = GlassTokens.shadow(dark))
                        .clip(shape)
                        .then(
                            if (blurOn) {
                                Modifier.hazeEffect(haze, com.ai.assistance.quro.ui.theme.GlassHazeStyles.panel(dark))
                            } else {
                                Modifier.glassBackdrop(dark)
                            },
                        )
                        .border(GlassTokens.HairlineWidth, GlassTokens.highlight(dark), shape)
                        .pointerInput(widthPx) {
                            drawerDragGestures(
                                opening = false,
                                claimPx = claimPx,
                                rejectPx = rejectPx,
                                enabled = { drawerOpen },
                                onDrag = { dx -> scope.launch { offset.snapTo((offset.value + dx).coerceIn(-widthPx, 0f)) } },
                                onEnd = { v ->
                                    val f = (offset.value + widthPx) / widthPx
                                    animateTo(settleOpen(f, v, flingThreshold), v)
                                },
                            )
                        },
                ) {
                    val shown = current
                    val persisted = shown?.let { com.ai.assistance.quro.ui.chat.ChatViewModelStore.rememberPersistedId(it) }
                    listPane(
                        persisted,
                        if (shown != null && isDraftSessionId(persisted)) shown else null,
                    ) { picked ->
                        current = picked
                        animateTo(false)
                    }
                }
            }
        }
    }
}

/**
 * 抽屉的横向手势（规则照 Codex Host：竖着滑超过 12dp 且更偏竖、或者反方向超过 12dp，就让给内容；
 * 顺方向 16dp 且横向是竖向 1.5 倍以上才接手）。只在 Main 阶段看子组件没吃掉的事件，
 * 所以代码块横滑、列表竖滑、输入框都不受影响。
 */
private suspend fun androidx.compose.ui.input.pointer.PointerInputScope.drawerDragGestures(
    opening: Boolean,
    claimPx: Float,
    rejectPx: Float,
    enabled: () -> Boolean,
    onDrag: (Float) -> Unit,
    onEnd: (Float) -> Unit,
    onTap: (() -> Unit)? = null,
) {
    val sign = if (opening) 1f else -1f
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Main)
        if (!enabled()) return@awaitEachGesture
        val tracker = VelocityTracker()
        tracker.addPosition(down.uptimeMillis, down.position)
        var totalX = 0f
        var totalY = 0f
        var claimed = false
        var moved = false
        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Main)
            val change = event.changes.firstOrNull { it.id == down.id } ?: break
            if (!change.pressed) {
                if (claimed) {
                    val v = tracker.calculateVelocity().x
                    onEnd(v)
                } else if (!moved && onTap != null && !change.isConsumed) {
                    change.consume()
                    onTap()
                }
                break
            }
            if (event.changes.size > 1) {
                if (claimed) onEnd(0f)
                break
            }
            if (!claimed && change.isConsumed) break
            val delta = change.positionChange()
            totalX += delta.x
            totalY += delta.y
            tracker.addPosition(change.uptimeMillis, change.position)
            if (abs(totalX) > viewConfiguration.touchSlop / 2 || abs(totalY) > viewConfiguration.touchSlop / 2) moved = true
            if (!claimed) {
                val dx = totalX * sign
                val dy = abs(totalY)
                if ((dy > rejectPx && dy >= abs(dx) / 1.5f) || dx < -rejectPx) break
                if (dx < claimPx || dx < dy * 1.5f) continue
                claimed = true
                onDrag(totalX)
                change.consume()
                continue
            }
            onDrag(delta.x)
            change.consume()
        }
    }
}

@Composable
private fun rememberReduceMotion(): Boolean {
    val context = androidx.compose.ui.platform.LocalContext.current
    return remember(context) {
        runCatching {
            android.provider.Settings.Global.getFloat(
                context.contentResolver,
                android.provider.Settings.Global.ANIMATOR_DURATION_SCALE,
                1f,
            ) == 0f
        }.getOrDefault(false)
    }
}

