package com.ai.assistance.quro.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.ai.assistance.quro.ui.theme.ChatColors

/**
 * [T-phone-home] 浮在对话上面的毛玻璃小按钮（设计参考 Codex Host 手机端顶栏：
 * 左边一个圆钮开侧边栏，右边一个胶囊装「新对话」等按钮）。
 *
 * 尺寸、颜色照 Codex Host 的「水滴」按钮：圆钮 36dp（外面留够 44dp 点按区），
 * 胶囊高 36dp、内边 3dp、每个按钮 34dp，图标 17dp；0.5dp 细边、顶边一道内高光、
 * 轻阴影；按下缩到 0.94（胶囊里的按钮 0.92）并加一层底色，140ms。
 * 真模糊（Android 12+）在 D1b 再加，这里是不模糊时的数值。
 */
object GlassDroplet {
    val Size = 36.dp
    val ItemSize = 34.dp
    val IconSize = 17.dp
    const val PRESS_MS = 140

    fun fill(dark: Boolean): Color = if (dark) Color(0xC724262C) else Color.White.copy(alpha = 0.84f)
    fun border(dark: Boolean): Color = if (dark) Color.White.copy(alpha = 0.14f) else Color(0x1A0F1115)
    fun innerHighlight(dark: Boolean): Color = if (dark) Color.White.copy(alpha = 0.28f) else Color.White.copy(alpha = 0.72f)
    fun shadow(dark: Boolean): Color = if (dark) Color.Black.copy(alpha = 0.42f) else Color(0x1C0F1115)
    fun pressedFill(dark: Boolean): Color = if (dark) Color.White.copy(alpha = 0.18f) else Color.White.copy(alpha = 0.56f)
    /** 侧边栏按钮上「别的对话在等你」的小圆点（琥珀色，深浅色都看得清）。 */
    val WaitingBadge = Color(0xFFF5A524)
    val PressEasing = androidx.compose.animation.core.CubicBezierEasing(0.25f, 0.1f, 0.25f, 1f)
}

/** 水滴按钮的底：阴影、填充、细边、顶边内高光。 */
fun Modifier.glassDroplet(dark: Boolean, shape: Shape): Modifier = this
    .shadow(elevation = 4.dp, shape = shape, clip = false, ambientColor = GlassDroplet.shadow(dark), spotColor = GlassDroplet.shadow(dark))
    .clip(shape)
    .background(GlassDroplet.fill(dark), shape)
    .drawWithContent {
        drawContent()
        val y = 0.5.dp.toPx()
        drawLine(
            GlassDroplet.innerHighlight(dark),
            start = Offset(size.height / 2f, y),
            end = Offset(size.width - size.height / 2f, y),
            strokeWidth = 1.dp.toPx(),
        )
    }
    .border(0.5.dp, GlassDroplet.border(dark), shape)

@Composable
private fun pressScale(interaction: MutableInteractionSource, pressedScale: Float): State<Float> {
    val pressed by interaction.collectIsPressedAsState()
    return animateFloatAsState(
        targetValue = if (pressed) pressedScale else 1f,
        animationSpec = tween(GlassDroplet.PRESS_MS, easing = GlassDroplet.PressEasing),
        label = "glassPress",
    )
}

@Composable
fun GlassIconButton(
    icon: ImageVector,
    contentDescription: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    /** 右上角小圆点（别的对话有新回复 / 等你确认时亮）。 */
    badge: Color? = null,
) {
    val dark = ChatColors.isDark
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by pressScale(interaction, 0.94f)
    Box(
        modifier
            .size(44.dp)
            .clickable(interactionSource = interaction, indication = null, role = Role.Button, onClick = onClick)
            .then(if (contentDescription != null) Modifier.semantics { this.contentDescription = contentDescription } else Modifier),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .size(GlassDroplet.Size)
                .graphicsLayer { scaleX = scale; scaleY = scale }
                .glassDroplet(dark, CircleShape)
                .then(if (pressed) Modifier.background(GlassDroplet.pressedFill(dark), CircleShape) else Modifier),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(GlassDroplet.IconSize), tint = LocalContentColor.current)
        }
        if (badge != null) {
            Box(
                Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = 6.dp, end = 6.dp)
                    .size(8.dp)
                    .background(badge, CircleShape)
                    .border(1.5.dp, GlassDroplet.fill(dark).copy(alpha = 1f), CircleShape),
            )
        }
    }
}

/** 胶囊：几个图标按钮挨着放，共用一块毛玻璃；只有一个按钮时就是 36dp 的圆。 */
@Composable
fun GlassPill(modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) {
    Row(
        modifier
            .padding(vertical = 4.dp)
            .height(GlassDroplet.Size)
            .glassDroplet(ChatColors.isDark, RoundedCornerShape(50))
            .padding(horizontal = 1.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        content = content,
    )
}

/** 胶囊里的一个按钮。 */
@Composable
fun GlassPillItem(icon: ImageVector, contentDescription: String?, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by pressScale(interaction, 0.92f)
    val tint = LocalContentColor.current
    Box(
        Modifier
            .size(GlassDroplet.ItemSize)
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .clip(CircleShape)
            .then(if (pressed) Modifier.background(tint.copy(alpha = 0.09f)) else Modifier)
            .clickable(interactionSource = interaction, indication = null, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = contentDescription, modifier = Modifier.size(GlassDroplet.IconSize))
    }
}

object GlassGlyphs {
    /** 侧边栏：圆角矩形，左边三分之一一道竖线。 */
    val Sidebar: ImageVector by lazy {
        ImageVector.Builder(
            name = "GlassSidebar",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply {
            val stroke = SolidColor(Color.Black)
            path(stroke = stroke, strokeLineWidth = 1.8f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(6.5f, 4.5f)
                horizontalLineTo(17.5f)
                arcTo(3f, 3f, 0f, isMoreThanHalf = false, isPositiveArc = true, x1 = 20.5f, y1 = 7.5f)
                verticalLineTo(16.5f)
                arcTo(3f, 3f, 0f, isMoreThanHalf = false, isPositiveArc = true, x1 = 17.5f, y1 = 19.5f)
                horizontalLineTo(6.5f)
                arcTo(3f, 3f, 0f, isMoreThanHalf = false, isPositiveArc = true, x1 = 3.5f, y1 = 16.5f)
                verticalLineTo(7.5f)
                arcTo(3f, 3f, 0f, isMoreThanHalf = false, isPositiveArc = true, x1 = 6.5f, y1 = 4.5f)
                close()
            }
            path(stroke = stroke, strokeLineWidth = 1.8f, strokeLineCap = StrokeCap.Round) {
                moveTo(9.5f, 5f)
                verticalLineTo(19f)
            }
        }.build()
    }
}
