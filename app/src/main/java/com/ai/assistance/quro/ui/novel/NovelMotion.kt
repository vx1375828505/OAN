package com.ai.assistance.quro.ui.novel

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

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

/** 供标题/书名/金句使用：衬线 + 半粗。中文是否真变宋体见 [NovelSerif] 的说明。 */
@Composable
fun NovelSerifTitle(
    text: String,
    modifier: Modifier = Modifier,
    size: androidx.compose.ui.unit.TextUnit = NovelType.title2,
    color: Color = Color.Unspecified,
) {
    NovelBlurText(
        text = text,
        modifier = modifier,
        style = androidx.compose.ui.text.TextStyle(
            fontFamily = NovelSerif,
            fontWeight = FontWeight.SemiBold,
            fontSize = size,
            lineHeight = size * 1.35f,
        ),
        color = color,
    )
}
