package com.ai.assistance.quro.ui.novel.graph

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import com.ai.assistance.quro.core.novel.graph.RelationKind
import com.ai.assistance.quro.ui.theme.GlassTokens

/**
 * [T-novel-graph-ai] 关系图的颜色和线型——和 [GraphMetrics] 的尺寸一起，是关系图样式的唯一来源。
 *
 * 关系图的样式由代码定死：AI 只写「谁和谁、什么关系、多深」，长什么样全看这里。
 * 跟着全局的毛玻璃主题走：底色、描边、高光都取 [GlassTokens]，亮暗两套。
 */
class GraphStyle private constructor(val dark: Boolean) {

    // ── 底 ──
    val page: Color = if (dark) GlassTokens.PageDark else GlassTokens.PageLight
    val ink: Color = if (dark) GlassTokens.InkDark else GlassTokens.InkLight
    val inkSecondary: Color = ink.copy(alpha = if (dark) 0.62f else 0.56f)
    val accent: Color = if (dark) GlassTokens.AccentDark else GlassTokens.AccentLight
    val hairline: Color = GlassTokens.hairline(dark)
    val highlight: Color = GlassTokens.highlight(dark)

    /** 背景上的细点阵（像设计软件的画板），随平移缩放一起动，让人知道自己在拖。 */
    val gridDot: Color = if (dark) Color.White.copy(alpha = 0.055f) else Color.Black.copy(alpha = 0.06f)

    // ── 节点 ──
    /** 节点的玻璃填充：上亮下略暗的径向渐变，中间压一层簇色。 */
    fun nodeTop(cluster: Int): Color = clusterColor(cluster).let { c ->
        if (dark) mix(c, Color.White, 0.18f) else mix(c, Color.White, 0.42f)
    }

    fun nodeBottom(cluster: Int): Color = clusterColor(cluster).let { c ->
        if (dark) mix(c, Color.Black, 0.28f) else mix(c, Color.Black, 0.06f)
    }

    val nodeRim: Color = if (dark) Color.White.copy(alpha = 0.28f) else Color.White.copy(alpha = 0.85f)
    val nodeGlyph: Color = Color.White
    val nodeShadow: Color = if (dark) Color.Black.copy(alpha = 0.45f) else Color(0xFF1B2440).copy(alpha = 0.16f)

    /** 主角外圈。 */
    val protagonistRing: Color = accent

    /** 名字胶囊。 */
    val nameFill: Color = if (dark) Color(0xFF26272B).copy(alpha = 0.78f) else Color.White.copy(alpha = 0.82f)
    val nameText: Color = ink

    /** 簇的淡色光晕（同一伙人底下垫一片）。 */
    fun clusterHalo(cluster: Int): Color = clusterColor(cluster).copy(alpha = if (dark) 0.10f else 0.08f)

    /** 簇名字。 */
    fun clusterLabel(cluster: Int): Color = clusterColor(cluster).copy(alpha = if (dark) 0.85f else 0.75f)

    fun clusterColor(cluster: Int): Color {
        val palette = if (dark) CLUSTERS_DARK else CLUSTERS_LIGHT
        return palette[((cluster % palette.size) + palette.size) % palette.size]
    }

    // ── 边 ──
    fun kindColor(kind: RelationKind): Color = when (kind) {
        RelationKind.FAMILY -> if (dark) Color(0xFFF2A65A) else Color(0xFFE8913A)
        RelationKind.LOVE -> if (dark) Color(0xFFF27AA6) else Color(0xFFE5508A)
        RelationKind.MENTOR -> if (dark) Color(0xFF4CC3B3) else Color(0xFF2A9D8F)
        RelationKind.FRIEND -> if (dark) Color(0xFF5FCB8A) else Color(0xFF3FA66B)
        RelationKind.ALLY -> if (dark) Color(0xFF7AAAFF) else Color(0xFF3A68CC)
        RelationKind.SUPERIOR -> if (dark) Color(0xFFA28BFF) else Color(0xFF7A5AE0)
        RelationKind.RIVAL -> if (dark) Color(0xFFE3BC4A) else Color(0xFFC79A1E)
        RelationKind.ENEMY -> if (dark) Color(0xFFFF6B6B) else Color(0xFFD64545)
        RelationKind.OTHER -> if (dark) Color(0xFF9AA0AA) else Color(0xFF8A8F98)
    }

    /** 线平时的不透明度：图大了线多，淡一点不然一团乱麻。 */
    fun edgeAlpha(edgeCount: Int): Float = when {
        edgeCount <= 30 -> 0.78f
        edgeCount <= 80 -> 0.62f
        else -> 0.5f
    }

    /** 边标签胶囊。 */
    val edgeLabelFill: Color = if (dark) Color(0xFF1E1F23).copy(alpha = 0.86f) else Color.White.copy(alpha = 0.9f)

    companion object {
        private val LIGHT = GraphStyle(false)
        private val DARK = GraphStyle(true)

        fun of(dark: Boolean): GraphStyle = if (dark) DARK else LIGHT

        /** 线型：敌对虚线、竞争点线、其他细点线，别的实线。 */
        fun dash(kind: RelationKind, density: Float): PathEffect? = when (kind) {
            RelationKind.ENEMY -> PathEffect.dashPathEffect(floatArrayOf(10f * density, 6f * density))
            RelationKind.RIVAL -> PathEffect.dashPathEffect(floatArrayOf(1.5f * density, 5.5f * density))
            RelationKind.OTHER -> PathEffect.dashPathEffect(floatArrayOf(2f * density, 4f * density))
            else -> null
        }

        fun cap(kind: RelationKind): StrokeCap =
            if (kind == RelationKind.RIVAL || kind == RelationKind.OTHER) StrokeCap.Round else StrokeCap.Butt

        /** 簇色：八个柔和色相，亮暗各一套，同明度。 */
        private val CLUSTERS_LIGHT = listOf(
            Color(0xFF5B7FD6), // 蓝
            Color(0xFF3FA88F), // 青绿
            Color(0xFFD9825B), // 橙
            Color(0xFF9A6FD6), // 紫
            Color(0xFFD5668C), // 玫红
            Color(0xFF6FA34A), // 草绿
            Color(0xFF3E9BC4), // 天蓝
            Color(0xFFB08A3E), // 赭
        )
        private val CLUSTERS_DARK = listOf(
            Color(0xFF7FA2F2),
            Color(0xFF5CC6AC),
            Color(0xFFEE9C77),
            Color(0xFFB491F2),
            Color(0xFFEE86AA),
            Color(0xFF8DC167),
            Color(0xFF61B9E0),
            Color(0xFFCFA85A),
        )

        fun mix(a: Color, b: Color, t: Float): Color = Color(
            red = a.red + (b.red - a.red) * t,
            green = a.green + (b.green - a.green) * t,
            blue = a.blue + (b.blue - a.blue) * t,
            alpha = a.alpha + (b.alpha - a.alpha) * t,
        )
    }
}
