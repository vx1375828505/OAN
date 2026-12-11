package com.ai.assistance.quro.ui.novel

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ai.assistance.quro.i18n.uppercaseForDisplay
import com.ai.assistance.quro.ui.theme.ChatColors

/**
 * [T-novel-glass] 毛边玻璃：iOS 26 Liquid Glass 的 Compose 近似。
 *
 * ## 为什么是"近似"
 * 上游 `SidebarSurfaces.swift`（tag 0-beta-build48）的做法是：iOS 26+ 直接用系统
 * `glassEffect`；更早的系统**主动降级**成"实色卡片 + 一条 0.5pt 细边"，并且注释里
 * 明写不自己画模糊——模糊是离屏渲染，那个列表出过两次滚动性能事故。
 * Android 侧没有等价的后台模糊（`Modifier.blur` 模糊的是自己不是背后），所以这里
 * 只做三件事，全部是廉价绘制：
 *   1. 半透明竖向渐变填充（上亮下暗，模拟玻璃厚度）
 *   2. 0.75dp 渐变描边（左上偏亮、右下偏暗——"毛边"全靠它）
 *   3. 一层柔和阴影把卡片从页面底上托起来
 * 不做 blur、不做 shader、不加动画：列表滚动时零额外开销。
 *
 * ## 令牌
 * 圆角/描边/透明度全部来自 [NovelDesign]，这里不写裸数值。
 */
@Composable
fun NovelGlassCard(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    // 必须用 App 内主题（ChatColors.isDark），不能用系统深色：用户在「外观」里选的
    // 主题可以和系统不一致，InAppThemeSourceGuardTest 会拦下 isSystemInDarkTheme。
    val dark = ChatColors.isDark
    val shape = RoundedCornerShape(NovelGlassRadius)
    val fill = Brush.verticalGradient(
        listOf(
            if (dark) NovelGlassFillTopDark else NovelGlassFillTopLight,
            if (dark) NovelGlassFillBottomDark else NovelGlassFillBottomLight,
        ),
    )
    // 描边的亮暗差就是"毛边"：上沿吃光、下沿背光。
    // [T-novel-glass-l1] 2026-12-08 从竖向渐变改成 150° 斜向：镜面高光从左上打进来，
    // 右上会自然暗下去，比"上亮下暗"更像一块有厚度的玻璃。仍是纯 Paint 操作。
    val edgeTop = if (dark) NovelGlassEdgeTopDark else NovelGlassEdgeTopLight
    val edgeBottom = if (dark) NovelGlassEdgeBottomDark else NovelGlassEdgeBottomLight
    val edge = Brush.linearGradient(
        0f to edgeTop,
        0.42f to edgeBottom,
        1f to edgeTop.copy(alpha = edgeTop.alpha * 0.55f),
    )
    // 内沿：顶部一条细高光（吃光面）、底部一条细暗线（背光面）。
    // 这两条是"厚度感"的关键——只有外描边会显得像贴纸，加了内沿才像一块实体玻璃。
    val innerTop = if (dark) Color.White.copy(alpha = 0.18f) else Color.White.copy(alpha = 0.85f)
    val innerBottom = if (dark) Color.Black.copy(alpha = 0.30f) else Color.Black.copy(alpha = 0.06f)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .shadow(
                elevation = NovelGlassShadow,
                shape = shape,
                ambientColor = Color.Black.copy(alpha = if (dark) 0.35f else 0.10f),
                spotColor = Color.Black.copy(alpha = if (dark) 0.45f else 0.14f),
            )
            .clip(shape)
            .background(fill)
            .drawBehind {
                // 1 物理像素的线，别用 dp 换算后取整成 0
                val hairline = 1f
                drawLine(
                    color = innerTop,
                    start = Offset(0f, hairline / 2),
                    end = Offset(size.width, hairline / 2),
                    strokeWidth = hairline,
                )
                drawLine(
                    color = innerBottom,
                    start = Offset(0f, size.height - hairline / 2),
                    end = Offset(size.width, size.height - hairline / 2),
                    strokeWidth = hairline,
                )
            }
            .border(NovelGlassStrokeWidth, edge, shape),
        content = content,
    )
}

/**
 * 分组标题 + 玻璃卡片 + 脚注，版式与 `SettingsSection` 逐格对齐
 * （标题 32dp 内缩、卡片 16dp 内缩、卡片上方 24dp），只是把卡片面换成玻璃。
 */
@Composable
fun NovelGlassSection(
    header: String?,
    footer: String? = null,
    modifier: Modifier = Modifier,
    // [T-novel-literary-font] 本书开了文艺字体时，分组标题换成衬线族。
    // 只换标题不换正文：阅读区的字该不该文艺是另一件事，别在这里顺手改掉。
    literary: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    val serifFamily = rememberNovelSerifFamily(literary)
    // Text 的显式参数会盖过 style 里的同名值，所以字距在这里算好、只走一个出口，
    // 别指望 style 里的 letterSpacing 生效。
    val headerSpacing = if (literary) 1.2.sp else 0.5.sp
    Column(modifier = modifier.fillMaxWidth().padding(top = 24.dp)) {
        if (header != null) {
            Text(
                text = header.uppercaseForDisplay(),
                style = if (literary) {
                    MaterialTheme.typography.labelSmall.copy(
                        fontFamily = serifFamily,
                        fontWeight = FontWeight.SemiBold,
                    )
                } else {
                    MaterialTheme.typography.labelSmall
                },
                color = NovelTextSecondary,
                fontWeight = FontWeight.Medium,
                letterSpacing = headerSpacing,
                modifier = Modifier.padding(start = 32.dp, end = 32.dp, bottom = 8.dp),
            )
        }
        NovelGlassCard(content = content)
        if (footer != null) {
            Text(
                text = footer,
                style = MaterialTheme.typography.bodySmall,
                color = NovelTextTertiary,
                modifier = Modifier.padding(start = 32.dp, end = 32.dp, top = 8.dp),
            )
        }
    }
}