package com.ai.assistance.quro.ui.novel

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ai.assistance.quro.i18n.uppercaseForDisplay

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
    // [T-ui-rework] Bookshelf and leftover glass cards become full-width rows.
    Column(
        modifier = modifier.fillMaxWidth(),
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
        // [T-ui-rework] Novel sections are full-width rows, not glass cards.
        Column(modifier = Modifier.fillMaxWidth(), content = content)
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