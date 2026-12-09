package com.ai.assistance.quro.ui.novel

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import com.ai.assistance.quro.core.novel.NovelFontStore

/**
 * [T-novel-blur-text] 文字虚化聚焦：从雾里浮出来。
 *
 * ## 配方来源（不是自创）
 * 复刻 React Bits「Blur Text」的官方默认值——它的页面写的是：
 * `Blur 10px · Distance 50px · Step 0.35s · Animate By Words · Trigger View`。
 * 这里按 Compose 的习惯把时长拉到 620ms（0.35s 的单词节奏在整句上偏快，像加载动画），
 * 位移从 50px 收到 14dp（手机上行高小，50px 会整句跳）。
 *
 * ## 三个必须知道的实现事实
 * 1. **`Modifier.blur` 只在 API 31+ 生效**，更低版本是 no-op——那时只剩淡入 + 上浮，
 *    仍然成立，只是没有"雾"。这符合本项目"能降级就降级"的一贯做法，不用写版本分支。
 * 2. **模糊的是自己，不是背后**。想模糊背景必须用 Haze 那类库（见升级方案页第 03 节）。
 * 3. **只播一次**。进入组合时触发，不循环——循环动画耗电且廉价，也会让截图/预览白屏。
 *
 * ## 用在哪
 * 章节标题、书名、每章第一句。**一屏只留一种主运镜**：这里用了虚化，就别再给卡片加光斑。
 * 正文不要用（阅读效率优先）。
 */
@Composable
fun NovelBlurText(
    text: String,
    modifier: Modifier = Modifier,
    style: TextStyle = MaterialTheme.typography.titleLarge,
    color: Color = Color.Unspecified,
    durationMillis: Int = 620,
    blurRadius: Dp = 10.dp,
    distance: Dp = 14.dp,
    play: Boolean = true,
) {
    val progress = remember { Animatable(0f) }
    LaunchedEffect(play, text) {
        if (play) {
            progress.animateTo(
                targetValue = 1f,
                animationSpec = tween(durationMillis = durationMillis, easing = FastOutSlowInEasing),
            )
        } else {
            progress.snapTo(0f)
        }
    }
    val p = progress.value
    Text(
        text = text,
        modifier = modifier
            .graphicsLayer {
                alpha = p
                translationY = (1f - p) * distance.toPx()
            }
            // 进度到 1 时半径为 0，等于不加模糊层，稳态零开销。
            // 注意是 Dp * Float，不是 Float * Dp——后者没有 times 重载，编译不过。
            .blur(blurRadius * (1f - p)),
        style = style,
        color = color,
    )
}

/**
 * [T-novel-stagger-reveal] 逐条浮入：列表入场时每条错开 [staggerMillis]。
 *
 * 配方同 React Bits「Scroll Reveal / Fade Content」（每条错开约 90ms）。
 * 只给首屏用：`LazyColumn` 里滚动中出现的行不要套，否则滚动会一直闪。
 */
@Composable
fun NovelStaggerReveal(
    index: Int,
    modifier: Modifier = Modifier,
    baseMillis: Int = 500,
    staggerMillis: Int = 90,
    content: @Composable () -> Unit,
) {
    val progress = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        progress.animateTo(
            targetValue = 1f,
            animationSpec = tween(
                durationMillis = baseMillis,
                delayMillis = index * staggerMillis,
                easing = FastOutSlowInEasing,
            ),
        )
    }
    val p = progress.value
    Column(
        modifier = modifier.graphicsLayer {
            alpha = p
            translationY = (1f - p) * 12.dp.toPx()
        },
    ) { content() }
}

/**
 * [T-novel-literary-font] 解析本书该用的衬线族。
 *
 * 顺序：作品开了文艺字体且**字体已下载** → 用霞鹜文楷；否则回退 [NovelSerif]
 * （`FontFamily.Serif`，中文在多数机器上仍是黑体）。回退是静默的、故意的：
 * 没网、下载失败、用户刚关掉，都不该让标题变成空白或崩。
 *
 * `remember(enabled)` 是关键——`Typeface.createFromFile` 解析 13MB 字库有实测开销，
 * 不能每次重组都建。开关一翻转，重组一次拿到新族，符合预期。
 */
@Composable
fun rememberNovelSerifFamily(enabled: Boolean): FontFamily {
    val context = LocalContext.current
    val downloaded = if (enabled) remember(enabled) { NovelFontStore.fontFamily(context) } else null
    return downloaded ?: NovelSerif
}

/** 供标题/书名/金句使用：衬线 + 半粗 + 一次虚化入场。 */
@Composable
fun NovelSerifTitle(
    text: String,
    modifier: Modifier = Modifier,
    size: androidx.compose.ui.unit.TextUnit = NovelType.title2,
    color: Color = Color.Unspecified,
    literary: Boolean = false,
) {
    val family = rememberNovelSerifFamily(literary)
    // [T-novel-xuanzhi] 宣纸墨韵：标题改成逐字「墨迹晕开」，不再整句虚化。
    NovelInkText(
        text = text,
        modifier = modifier,
        style = androidx.compose.ui.text.TextStyle(
            fontFamily = family,
            fontWeight = FontWeight.SemiBold,
            fontSize = size,
            lineHeight = size * 1.35f,
        ),
        color = color,
    )
}

// ─── [T-novel-xuanzhi] 宣纸墨韵第一批（2026-12-10，主人选定方向）──────────────────

/**
 * 墨迹浮现：一个字一个字从淡到浓，整句同时由微糊变清，像墨落在宣纸上慢慢晕开。
 *
 * 做法是给每个字单独一段颜色透明度（`AnnotatedString`），不是每个字一个 `Text`——
 * 这样换行、对齐、选中都和普通文字一样。每字错开 [perCharMillis]，单字晕开 [fadeMillis]；
 * 标题再长，整段也不超过约 1.4 秒（长了就自动缩短每字间隔）。只播一次。
 * 模糊同 [NovelBlurText]：API 31 以下没有模糊，只剩逐字淡入。
 */
@Composable
fun NovelInkText(
    text: String,
    modifier: Modifier = Modifier,
    style: TextStyle = MaterialTheme.typography.titleLarge,
    color: Color = Color.Unspecified,
    perCharMillis: Int = 55,
    fadeMillis: Int = 420,
    blurRadius: Dp = 6.dp,
) {
    val step = if (text.length <= 1) perCharMillis else minOf(perCharMillis, 1000 / (text.length - 1)).coerceAtLeast(8)
    val total = (text.length - 1).coerceAtLeast(0) * step + fadeMillis
    val progress = remember(text) { Animatable(0f) }
    LaunchedEffect(text) {
        progress.animateTo(1f, animationSpec = tween(durationMillis = total, easing = LinearEasing))
    }
    val base = color.takeOrElse { style.color.takeOrElse { LocalContentColor.current } }
    val p = progress.value
    val elapsed = p * total
    val annotated = buildAnnotatedString {
        text.forEachIndexed { i, ch ->
            val local = ((elapsed - i * step) / fadeMillis).coerceIn(0f, 1f)
            val ink = FastOutSlowInEasing.transform(local)
            withStyle(SpanStyle(color = base.copy(alpha = base.alpha * ink))) { append(ch) }
        }
    }
    Text(
        text = annotated,
        modifier = modifier.blur(blurRadius * (1f - p)),
        style = style,
    )
}

/**
 * 打字机 + 笔尖：AI 写的字按顺序出现，末尾跟一个朱砂色的笔尖「▎」，写完笔尖收起。
 *
 * 只在第一次显示时播（[text] 变了会重播）；字多时整段压在约 [maxMillis] 内播完，
 * 不让用户干等。播完就是普通文字。
 */
@Composable
fun NovelTypewriterText(
    text: String,
    modifier: Modifier = Modifier,
    style: TextStyle = MaterialTheme.typography.bodyMedium,
    color: Color = Color.Unspecified,
    charsPerSecond: Int = 60,
    maxMillis: Int = 1500,
) {
    val total = minOf(maxMillis, (text.length * 1000) / charsPerSecond.coerceAtLeast(1)).coerceAtLeast(1)
    val progress = remember(text) { Animatable(0f) }
    LaunchedEffect(text) {
        progress.animateTo(1f, animationSpec = tween(durationMillis = total, easing = LinearEasing))
    }
    val shown = (progress.value * text.length).toInt().coerceIn(0, text.length)
    val typing = shown < text.length
    val pen = NovelAccent
    val annotated = buildAnnotatedString {
        append(text.substring(0, shown))
        if (typing) withStyle(SpanStyle(color = pen)) { append("▎") }
    }
    Text(text = annotated, modifier = modifier, style = style, color = color)
}

/**
 * 落款印章：保存成功时盖一个朱砂小印「存」，从大到小「啪」地按下，停一会儿再淡出。
 *
 * [trigger] 每变一次（且大于 0）盖一次；为 0 时什么都不画，也不占位。
 */
@Composable
fun NovelSealStamp(
    trigger: Int,
    modifier: Modifier = Modifier,
    label: String = "存",
) {
    if (trigger <= 0) return
    val scale = remember { Animatable(1.8f) }
    val alpha = remember { Animatable(0f) }
    LaunchedEffect(trigger) {
        scale.snapTo(1.8f)
        alpha.snapTo(0f)
        launch { alpha.animateTo(1f, tween(durationMillis = 120)) }
        scale.animateTo(1f, spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMedium))
        delay(900)
        alpha.animateTo(0f, tween(durationMillis = 420))
    }
    val ink = NovelAccent
    Box(
        modifier = modifier
            .graphicsLayer {
                scaleX = scale.value
                scaleY = scale.value
                rotationZ = -8f
                this.alpha = alpha.value
            }
            .size(20.dp)
            .border(1.5.dp, ink, RoundedCornerShape(3.dp)),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color = ink,
            style = TextStyle(fontFamily = NovelSerif, fontWeight = FontWeight.Bold, fontSize = 11.sp, lineHeight = 12.sp),
        )
    }
}

