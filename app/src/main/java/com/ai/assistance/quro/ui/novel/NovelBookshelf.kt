package com.ai.assistance.quro.ui.novel

import android.text.format.DateUtils
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ai.assistance.quro.R

/**
 * [T-novel-bookshelf] 书架：作品页从「设置列表」换成真正的书。
 *
 * 一本书 = 一枚按书名定色的书封（左侧书脊 + 首字）+ 衬线书名 + 统计 + 上次动笔时间。
 * 顶上一张「接着写」卡，一下回到最近改过的那一章——写作软件最常见的一步，不该藏在两级目录下面。
 * 加载时放骨架屏（和真实行同样高），数据到了不跳版；空书架给一枚墨圈。
 *
 * 全部动效只在按下 / 首次出现时播，稳态没有动画开销（骨架屏除外，它只在加载那一两百毫秒里存在）。
 */

// ─── 书封 ──────────────────────────────────────────────────────────────────────

/** 书封：按书名稳定取色，左侧一条深色书脊，中间书名首字（衬线、白字）。 */
@Composable
fun NovelBookCover(
    title: String,
    modifier: Modifier = Modifier,
    width: Dp = 40.dp,
    height: Dp = 54.dp,
    literary: Boolean = false,
) {
    val base = remember(title) { NovelInk.coverColor(title) }
    val glyph = remember(title) { coverGlyph(title) }
    val family = rememberNovelSerifFamily(literary)
    val shape = RoundedCornerShape(topStart = 3.dp, bottomStart = 3.dp, topEnd = 6.dp, bottomEnd = 6.dp)
    Box(
        modifier = modifier
            .size(width, height)
            .clip(shape)
            .background(
                Brush.linearGradient(
                    0f to base.copy(alpha = 0.86f).compositeOverWhite(),
                    1f to base,
                    start = Offset.Zero,
                    end = Offset(Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY),
                ),
            )
            .drawWithContent {
                drawContent()
                // 书脊：左边 4dp 深一档，再压一条细高光，像精装书的折痕
                val spine = 4.dp.toPx()
                drawRect(Color.Black.copy(alpha = 0.22f), size = Size(spine, size.height))
                drawRect(
                    Color.White.copy(alpha = 0.18f),
                    topLeft = Offset(spine, 0f),
                    size = Size(1f, size.height),
                )
                // 书口一侧一点暗角，封面才不像一块色卡
                drawRect(
                    Brush.horizontalGradient(
                        0.7f to Color.Transparent,
                        1f to Color.Black.copy(alpha = 0.12f),
                    ),
                )
            },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = glyph,
            modifier = Modifier.padding(start = 3.dp),
            style = TextStyle(
                fontFamily = family,
                fontWeight = FontWeight.SemiBold,
                fontSize = (height.value * 0.38f).sp,
                lineHeight = (height.value * 0.42f).sp,
            ),
            color = Color.White.copy(alpha = 0.94f),
            maxLines = 1,
        )
    }
}

/** 取书名里第一个「像字」的字符：跳过《》、空格、标点。全是符号就用「书」。 */
internal fun coverGlyph(title: String): String {
    val i = title.indexOfFirst { it.isLetterOrDigit() }
    if (i < 0) return "书"
    val cp = title.codePointAt(i)
    return String(Character.toChars(cp)).uppercase()
}

private fun Color.compositeOverWhite(): Color {
    val a = alpha
    return Color(
        red = red * a + (1f - a),
        green = green * a + (1f - a),
        blue = blue * a + (1f - a),
        alpha = 1f,
    )
}

// ─── 按压反馈 ──────────────────────────────────────────────────────────────────

/**
 * 按下时轻轻缩到 97%，松手弹回（弹簧，不是线性）。只改绘制层，不触发重排。
 * 和 `clickable` 共用一个 [interactionSource]，所以涟漪和缩放是同一次按压。
 */
@Composable
fun Modifier.novelPressScale(interactionSource: MutableInteractionSource, pressedScale: Float = 0.97f): Modifier {
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) pressedScale else 1f,
        animationSpec = spring(dampingRatio = 0.6f, stiffness = 700f),
        label = "novelPressScale",
    )
    return this.graphicsLayer {
        scaleX = scale
        scaleY = scale
    }
}

// ─── 书架行 ────────────────────────────────────────────────────────────────────

/**
 * 书架上的一本书。[tags] 是小标签（已绑会话 / 工作区），[trailing] 放「⋯」菜单。
 * 行高跟着两行文字走（约 78dp），触控区远超 44dp。
 */
@Composable
fun NovelBookRow(
    title: String,
    meta: String,
    edited: String?,
    tags: List<String>,
    onClick: () -> Unit,
    showDivider: Boolean,
    literary: Boolean,
    trailing: @Composable () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val haptic = LocalHapticFeedback.current
    Column {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .novelPressScale(interaction)
                .clickable(
                    interactionSource = interaction,
                    indication = androidx.compose.material3.ripple(),
                    role = Role.Button,
                ) {
                    haptic.performHapticFeedback(HapticFeedbackType.ContextClick)
                    onClick()
                }
                .heightIn(min = 76.dp)
                .padding(start = 14.dp, end = 4.dp, top = 12.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            NovelBookCover(title = title, literary = literary)
            Spacer(Modifier.width(14.dp))
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyLarge.copy(
                        fontFamily = rememberNovelSerifFamily(literary),
                        fontWeight = FontWeight.SemiBold,
                    ),
                    color = NovelTextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = meta,
                    style = MaterialTheme.typography.bodySmall,
                    color = NovelTextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (edited != null || tags.isNotEmpty()) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        if (edited != null) {
                            Text(
                                text = edited,
                                style = MaterialTheme.typography.labelSmall,
                                color = NovelTextTertiary,
                                maxLines = 1,
                            )
                        }
                        tags.forEach { NovelTag(it) }
                    }
                }
            }
            trailing()
        }
        if (showDivider) {
            HorizontalDivider(
                modifier = Modifier.padding(start = 68.dp),
                thickness = 0.5.dp,
                color = NovelSeparator,
            )
        }
    }
}

/** 小标签：朱砂淡底 + 朱砂字，一眼能看出「这本书有什么不一样」，又不抢书名。 */
@Composable
fun NovelTag(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp, lineHeight = 14.sp),
        color = NovelAccent,
        maxLines = 1,
        modifier = Modifier
            .clip(RoundedCornerShape(4.dp))
            .background(NovelAccent.copy(alpha = 0.10f))
            .padding(horizontal = 5.dp, vertical = 1.dp),
    )
}

// ─── 接着写 ────────────────────────────────────────────────────────────────────

/**
 * 「接着写」卡：最近改过的那一章，一下直达编辑页。
 * 右侧朱砂圆钮是唯一的强调色块——整页只有这一个，视线自然落在这里。
 */
@Composable
fun NovelContinueCard(
    bookTitle: String,
    chapterTitle: String,
    meta: String,
    literary: Boolean,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val haptic = LocalHapticFeedback.current
    val openDescription = stringResource(R.string.novel_continue_open_cd)
    Column(Modifier.padding(top = NovelRhythm.firstSectionTopGap)) {
        NovelGlassCard(modifier = Modifier.novelPressScale(interaction, pressedScale = 0.98f)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(
                        interactionSource = interaction,
                        indication = androidx.compose.material3.ripple(),
                        role = Role.Button,
                    ) {
                        haptic.performHapticFeedback(HapticFeedbackType.ContextClick)
                        onClick()
                    }
                    .semantics { contentDescription = openDescription }
                    .padding(horizontal = 14.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                NovelBookCover(title = bookTitle, width = 46.dp, height = 62.dp, literary = literary)
                Spacer(Modifier.width(14.dp))
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    Text(
                        text = stringResource(R.string.novel_continue_label),
                        style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 1.2.sp),
                        color = NovelAccent,
                        fontWeight = FontWeight.Medium,
                    )
                    Text(
                        text = chapterTitle,
                        style = MaterialTheme.typography.titleMedium.copy(
                            fontFamily = rememberNovelSerifFamily(literary),
                            fontWeight = FontWeight.SemiBold,
                        ),
                        color = NovelTextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = meta,
                        style = MaterialTheme.typography.bodySmall,
                        color = NovelTextSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(Modifier.width(10.dp))
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(NovelAccent),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        Icons.AutoMirrored.Filled.ArrowForward,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onPrimary,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        }
    }
}

// ─── 骨架屏 ────────────────────────────────────────────────────────────────────

/**
 * 加载占位：和书架行同样的高度和结构（书封块 + 两条字条），一道淡光从左扫到右。
 * 只在加载期间存在；数据一到整块换成真实内容，行高一致所以不跳版。
 */
@Composable
fun NovelSkeletonList(rows: Int = 3, cover: Boolean = true) {
    val transition = rememberInfiniteTransition(label = "novelSkeleton")
    val shift by transition.animateFloat(
        initialValue = -1f,
        targetValue = 2f,
        animationSpec = infiniteRepeatable(tween(1300, easing = LinearEasing), RepeatMode.Restart),
        label = "novelSkeletonShift",
    )
    val baseColor = NovelTextTertiary.copy(alpha = 0.16f)
    val glow = NovelTextTertiary.copy(alpha = 0.05f)
    Column(Modifier.padding(top = 24.dp)) {
        NovelGlassCard {
            repeat(rows) { i ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 76.dp)
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (cover) {
                        SkeletonBlock(40.dp, 54.dp, baseColor, glow, shift)
                        Spacer(Modifier.width(14.dp))
                    }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        SkeletonBlock(null, 14.dp, baseColor, glow, shift, widthFraction = 0.55f - i * 0.08f)
                        SkeletonBlock(null, 10.dp, baseColor, glow, shift, widthFraction = 0.8f - i * 0.1f)
                    }
                }
                if (i != rows - 1) {
                    HorizontalDivider(
                        modifier = Modifier.padding(start = if (cover) 68.dp else 14.dp),
                        thickness = 0.5.dp,
                        color = NovelSeparator,
                    )
                }
            }
        }
    }
}

@Composable
private fun SkeletonBlock(
    width: Dp?,
    height: Dp,
    base: Color,
    glow: Color,
    shift: Float,
    widthFraction: Float = 1f,
) {
    val sized = if (width != null) {
        Modifier.size(width, height)
    } else {
        Modifier.fillMaxWidth(widthFraction.coerceIn(0.2f, 1f)).height(height)
    }
    Box(
        modifier = sized
            .clip(RoundedCornerShape(4.dp))
            .drawWithContent {
                drawRect(base)
                val w = size.width
                val x = shift * w
                drawRect(
                    Brush.horizontalGradient(
                        colors = listOf(Color.Transparent, glow, Color.Transparent),
                        startX = x - w * 0.5f,
                        endX = x + w * 0.5f,
                    ),
                )
            },
    )
}

// ─── 空状态墨圈 ────────────────────────────────────────────────────────────────

/**
 * 一笔「圆相」：墨从淡到浓转一圈（不闭合，留一个口），右下角盖一枚朱砂小印。
 * 入场画一次（约 0.9 秒），之后是静态图；系统关了动画时直接是终态。
 */
@Composable
fun NovelEnsoMark(modifier: Modifier = Modifier, size: Dp = 64.dp) {
    val sweep = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        sweep.animateTo(1f, tween(900, easing = FastOutSlowInEasing))
    }
    val ink = NovelTextPrimary
    val seal = NovelAccent
    Canvas(modifier = modifier.size(size)) {
        val p = sweep.value
        val stroke = this.size.minDimension * 0.075f
        val inset = stroke
        val arcSize = Size(this.size.width - inset * 2, this.size.height - inset * 2)
        val total = 320f * p
        // 分段画：越往后越浓越粗，像笔锋走完一圈墨渐渐吃满
        val segments = 24
        for (s in 0 until segments) {
            val from = total * s / segments
            val span = total / segments + 0.6f
            val t = (s + 1f) / segments
            drawArc(
                color = ink.copy(alpha = 0.18f + 0.62f * t),
                startAngle = 120f + from,
                sweepAngle = span,
                useCenter = false,
                topLeft = Offset(inset, inset),
                size = arcSize,
                style = Stroke(width = stroke * (0.55f + 0.6f * t), cap = StrokeCap.Round),
            )
        }
        // 朱砂小印：圈画完才落下
        val sealAlpha = ((p - 0.75f) / 0.25f).coerceIn(0f, 1f)
        if (sealAlpha > 0f) {
            val s = this.size.minDimension * 0.22f
            drawRect(
                color = seal.copy(alpha = 0.9f * sealAlpha),
                topLeft = Offset(this.size.width - s, this.size.height - s),
                size = Size(s, s),
            )
        }
    }
}

// ─── 时间 ──────────────────────────────────────────────────────────────────────

/** 「3 小时前」这类相对时间；一分钟内说「刚刚」，时间在未来（换过时钟）也说「刚刚」。 */
@Composable
fun novelRelativeTime(millis: Long, now: Long = System.currentTimeMillis()): String {
    val justNow = stringResource(R.string.novel_time_just_now)
    if (millis <= 0L) return justNow
    val delta = now - millis
    if (delta < DateUtils.MINUTE_IN_MILLIS) return justNow
    return DateUtils.getRelativeTimeSpanString(
        millis,
        now,
        DateUtils.MINUTE_IN_MILLIS,
        DateUtils.FORMAT_ABBREV_RELATIVE,
    ).toString()
}

// ─── 目录页书头 ────────────────────────────────────────────────────────────────

/**
 * 目录页大标题下面一行：全书统计 +「接着写」小胶囊（这本书里最近改过的那一章）。
 * [continueLabel] 为 null（书里还没有章节）时只留统计。
 */
@Composable
fun NovelCatalogHeader(
    summary: String,
    continueLabel: String?,
    onContinue: () -> Unit,
) {
    val haptic = LocalHapticFeedback.current
    val interaction = remember { MutableInteractionSource() }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = NovelRhythm.screenHorizontalPadding)
            .padding(top = 2.dp),
    ) {
        Text(
            text = summary,
            style = MaterialTheme.typography.bodySmall,
            color = NovelTextSecondary,
        )
        if (continueLabel != null) {
            Spacer(Modifier.height(12.dp))
            Row(
                modifier = Modifier
                    .novelPressScale(interaction, pressedScale = 0.96f)
                    .clip(RoundedCornerShape(50))
                    .background(NovelAccent.copy(alpha = 0.10f))
                    .clickable(
                        interactionSource = interaction,
                        indication = androidx.compose.material3.ripple(),
                        role = Role.Button,
                    ) {
                        haptic.performHapticFeedback(HapticFeedbackType.ContextClick)
                        onContinue()
                    }
                    .padding(start = 14.dp, end = 10.dp, top = 8.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = continueLabel,
                    style = MaterialTheme.typography.labelLarge,
                    color = NovelAccent,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                Spacer(Modifier.width(6.dp))
                Icon(
                    Icons.AutoMirrored.Filled.ArrowForward,
                    contentDescription = null,
                    tint = NovelAccent,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
    }
}

/**
 * [T-novel-polish] 第三批：目录页的章节行。
 *
 * 以前用基座的 SettingsRow，看着像设置项。现在左边一个衬线序号（本卷第几章），
 * 副标题是「字数 · 上次动笔」，按下有轻微缩放 + 水波 + 轻点震动，与书架行同一手感。
 */
@Composable
fun NovelChapterRow(
    ordinal: Int,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
    showDivider: Boolean,
    literary: Boolean,
    trailing: @Composable () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val haptic = LocalHapticFeedback.current
    Column {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .novelPressScale(interaction, pressedScale = 0.985f)
                .clickable(
                    interactionSource = interaction,
                    indication = androidx.compose.material3.ripple(),
                    role = Role.Button,
                ) {
                    haptic.performHapticFeedback(HapticFeedbackType.ContextClick)
                    onClick()
                }
                .heightIn(min = 60.dp)
                .padding(start = 14.dp, end = 4.dp, top = 10.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = ordinal.toString(),
                style = MaterialTheme.typography.titleMedium.copy(fontFamily = NovelSerif),
                color = NovelTextTertiary,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                modifier = Modifier.width(28.dp),
            )
            Spacer(Modifier.width(10.dp))
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyLarge.copy(
                        fontFamily = rememberNovelSerifFamily(literary),
                    ),
                    color = NovelTextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = NovelTextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            trailing()
        }
        if (showDivider) {
            HorizontalDivider(
                modifier = Modifier.padding(start = 52.dp),
                thickness = 0.5.dp,
                color = NovelSeparator,
            )
        }
    }
}

/**
 * [T-novel-polish] 第三批：编辑页打开时的稿纸骨架（章名一条 + 九行正文），代替居中的转圈。
 * 行宽错落，最后一行短，看起来像一段文字而不是一排横杠。
 */
@Composable
fun NovelPaperSkeleton(modifier: Modifier = Modifier) {
    val transition = rememberInfiniteTransition(label = "novelPaperSkeleton")
    val shift by transition.animateFloat(
        initialValue = -1f,
        targetValue = 2f,
        animationSpec = infiniteRepeatable(tween(1300, easing = LinearEasing), RepeatMode.Restart),
        label = "novelPaperSkeletonShift",
    )
    val baseColor = NovelTextTertiary.copy(alpha = 0.16f)
    val glow = NovelTextTertiary.copy(alpha = 0.05f)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = NovelRhythm.screenHorizontalPadding, vertical = NovelRhythm.firstSectionTopGap),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        SkeletonBlock(null, 22.dp, baseColor, glow, shift, widthFraction = 0.45f)
        Spacer(Modifier.height(6.dp))
        PAPER_SKELETON_LINES.forEach { fraction ->
            SkeletonBlock(null, 12.dp, baseColor, glow, shift, widthFraction = fraction)
        }
    }
}

private val PAPER_SKELETON_LINES = listOf(0.96f, 1f, 0.92f, 0.98f, 0.6f, 0.94f, 1f, 0.88f, 0.42f)
