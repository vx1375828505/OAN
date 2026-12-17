package com.ai.assistance.quro.ui.theme

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * [T-glass-theme] OAN 默认主题：毛玻璃（设计参考 Codex Host 的 design-platform 令牌与 DESIGN.md，Compose 重写）。
 *
 * 2026-12-16 主人：「枯燥宣纸朱砂红，用它那个玻璃毛边」。宣纸 + 朱砂不再是默认，换成冷中性底、
 * 蓝色强调、半透明面板 + 0.5 像素级细描边 + 顶边高光 + 很轻的阴影。深色也是玻璃。
 *
 * 规则：
 * - Material 色板保持**不透明**：对话框、菜单、底部抽屉、页面切换时两页重叠，都靠它们不透明才不糊。
 *   玻璃感来自三处：页面底的柔光「壁纸」（[glassBackdrop]）、半透明顶栏、玻璃面板（[glassPanel]）。
 * - 柔光只画几层径向渐变，算一次缓存，不动画，低端机不掉帧。
 * - 真正的背后模糊（Android 12+）由 [GlassBlurPolicy] 决定开不开；Android 8～11、低内存机、省电时
 *   退回「假玻璃」（同样的半透明 + 描边 + 高光，不模糊）。
 * - 原宣纸主题（[paperColorScheme] / [paperChatPalette]）代码保留不删，以后可做成可选主题。
 */
object GlassTokens {
    // Codex Host neutral-bluish ramp + its blue (deepseek-500 / -400), darkened a step in light mode
    // so links and buttons on the page pass WCAG AA (4.7:1).
    val PageLight = Color(0xFFF3F5F8)
    val PageDark = Color(0xFF151517)

    val AccentLight = Color(0xFF3A68CC)
    val AccentDark = Color(0xFF7AAAFF)

    /**
     * [T-oan-glass-colors] For a fixed colour that must read in BOTH modes (an object constant,
     * a default parameter, a tool tint): between the two accents, about 4:1 on the light page
     * and 4.3:1 on the dark one. In a composable, prefer [ChatColors].link, which follows the mode.
     * Coloured icon tiles with a white glyph use [AccentLight] (5.2:1 against white).
     */
    val AccentAny = Color(0xFF4A78DB)

    val InkLight = Color(0xFF0F1115)
    val InkDark = Color(0xFFF9FAFB)

    /** 描边：Android 上 0.5dp 在部分屏幕会消失，取 0.75dp。 */
    val HairlineWidth: Dp = 0.75.dp

    fun hairline(dark: Boolean): Color = if (dark) Color.White.copy(alpha = 0.20f) else Color.Black.copy(alpha = 0.16f)

    /** 顶边那道内高光。 */
    fun highlight(dark: Boolean): Color = if (dark) Color.White.copy(alpha = 0.08f) else Color.White.copy(alpha = 0.65f)

    /** 面板填充：普通面板更透，突出的（弹出、输入框）更实。 */
    fun fill(dark: Boolean, prominent: Boolean): Color =
        if (dark) Color(0xFF232324).copy(alpha = if (prominent) 0.86f else 0.72f)
        else Color.White.copy(alpha = if (prominent) 0.86f else 0.72f)

    fun shadow(dark: Boolean): Color = if (dark) Color.Black.copy(alpha = 0.32f) else InkLight.copy(alpha = 0.08f)

    /** 页面底的柔光：位置、半径都是相对屏幕的比例。 */
    data class Glow(val color: Color, val x: Float, val y: Float, val radius: Float)

    fun glows(dark: Boolean): List<Glow> = if (dark) {
        listOf(
            Glow(Color(0xFF4176E6).copy(alpha = 0.16f), 0.10f, 0.02f, 0.85f),
            Glow(Color(0xFF7C5CFF).copy(alpha = 0.10f), 0.95f, 0.55f, 0.75f),
            Glow(Color(0xFF2F9E8F).copy(alpha = 0.08f), 0.20f, 1.00f, 0.70f),
        )
    } else {
        listOf(
            Glow(Color(0xFF7AAAFF).copy(alpha = 0.26f), 0.10f, 0.02f, 0.85f),
            Glow(Color(0xFFB7A6FF).copy(alpha = 0.20f), 0.95f, 0.55f, 0.75f),
            Glow(Color(0xFF8FE3D2).copy(alpha = 0.16f), 0.20f, 1.00f, 0.70f),
        )
    }
}

private val GlassLightScheme: ColorScheme = lightColorScheme(
    primary = GlassTokens.AccentLight,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFE4EDFD),
    onPrimaryContainer = Color(0xFF283142),
    inversePrimary = GlassTokens.AccentDark,
    secondary = Color(0xFF4F5866),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFE1E5EE),
    onSecondaryContainer = Color(0xFF1C2230),
    tertiary = Color(0xFF46617A),
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFDDE8F5),
    onTertiaryContainer = Color(0xFF0F2235),
    background = GlassTokens.PageLight,
    onBackground = GlassTokens.InkLight,
    surface = GlassTokens.PageLight,
    onSurface = GlassTokens.InkLight,
    surfaceVariant = Color.White,
    onSurfaceVariant = Color(0xFF61666B),
    surfaceTint = GlassTokens.AccentLight,
    surfaceContainerLowest = GlassTokens.PageLight,
    surfaceContainerLow = Color.White,
    surfaceContainer = Color.White,
    surfaceContainerHigh = Color(0xFFF9FAFB),
    surfaceContainerHighest = Color(0xFFEEF1F5),
    outline = Color(0xFFD3D8E0),
    outlineVariant = Color(0xFFE3E6EB),
)

private val GlassDarkScheme: ColorScheme = darkColorScheme(
    primary = GlassTokens.AccentDark,
    onPrimary = Color(0xFF0F1A33),
    primaryContainer = Color(0xFF34415B),
    onPrimaryContainer = Color(0xFFE4EDFD),
    inversePrimary = GlassTokens.AccentLight,
    secondary = Color(0xFFB6BFCC),
    onSecondary = Color(0xFF1C2230),
    secondaryContainer = Color(0xFF353A44),
    onSecondaryContainer = Color(0xFFE1E5EE),
    background = GlassTokens.PageDark,
    onBackground = GlassTokens.InkDark,
    surface = GlassTokens.PageDark,
    onSurface = GlassTokens.InkDark,
    surfaceVariant = Color(0xFF232324),
    onSurfaceVariant = Color(0xFFCFD3D6),
    surfaceTint = GlassTokens.AccentDark,
    surfaceContainerLowest = GlassTokens.PageDark,
    surfaceContainerLow = Color(0xFF232324),
    surfaceContainer = Color(0xFF232324),
    surfaceContainerHigh = Color(0xFF2C2C2E),
    surfaceContainerHighest = Color(0xFF353638),
    outline = Color(0xFF3A3B3F),
    outlineVariant = Color(0xFF2E2F33),
)

/** [T-glass-theme] App 的 Material 色板（不透明）。 */
fun glassColorScheme(dark: Boolean): ColorScheme = if (dark) GlassDarkScheme else GlassLightScheme

val GlassLightChatPalette = LightChatPalette.copy(
    background = GlassTokens.PageLight,
    secondaryBg = Color(0xFFEBEEF2),
    inputBg = Color(0xF7FFFFFF),
    inputIconBg = Color(0xFFEBEEF2),
    inputBorder = Color(0x29000000),
    primaryText = GlassTokens.InkLight,
    secondaryText = Color(0xFF5C6166),
    tertiaryText = Color(0x660F1115),
    disabledText = Color(0x2E0F1115),
    userBubble = Color(0xFFE4EDFD),
    toolBg = Color(0xFFEBEEF2),
    toolBorder = Color(0x14000000),
    toolCapsuleBg = Color(0xFFEBEEF2),
    separator = Color(0x1F000000),
    sendButton = GlassTokens.InkLight,
    sendButtonDisabled = Color(0x2E0F1115),
    inlineCodeBg = Color(0xFFEBEEF2),
    link = GlassTokens.AccentLight,
    blockquoteBar = Color(0x803A68CC),
    thinking = Color(0xFF5E6B82),
    toastBg = Color(0x2E3A68CC),
    tableBorder = Color(0x1F000000),
    sheetHeaderBg = Color.White,
    sheetHeaderBorder = Color(0x14000000),
)

val GlassDarkChatPalette = DarkChatPalette.copy(
    background = GlassTokens.PageDark,
    secondaryBg = Color(0xFF2C2C2E),
    inputBg = Color(0xF72C2C2E),
    inputIconBg = Color(0xFF232324),
    inputIconBorder = Color(0x33FFFFFF),
    inputBorder = Color(0x33FFFFFF),
    primaryText = GlassTokens.InkDark,
    secondaryText = Color(0xB3EBEEF2),
    tertiaryText = Color(0x4DEBEEF2),
    disabledText = Color(0x2EEBEEF2),
    userBubble = Color(0xFF2A3550),
    toolBg = Color(0xFF2C2C2E),
    toolBorder = Color(0x1FFFFFFF),
    toolCapsuleBg = Color(0xFF232324),
    separator = Color(0x26FFFFFF),
    sendButton = GlassTokens.InkDark,
    sendButtonDisabled = Color(0x2EEBEEF2),
    codeBlockBg = Color(0xFF1E1E20),
    inlineCodeBg = Color(0xFF2C2C2E),
    link = GlassTokens.AccentDark,
    blockquoteBar = Color(0x807AAAFF),
    thinking = Color(0xFFAEB7C6),
    toastBg = Color(0x2E7AAAFF),
    tableBorder = Color(0xFF3A3B3F),
    sheetHeaderBg = Color(0xFF232324),
)

/** [T-glass-theme] 聊天色板，和 [glassColorScheme] 同一个页面底。 */
fun glassChatPalette(dark: Boolean): ChatPalette = if (dark) GlassDarkChatPalette else GlassLightChatPalette

/** 背后模糊的开关：自动 / 开 / 关。 */
enum class GlassBlurMode { AUTO, ON, OFF }

/**
 * [T-glass-theme] 真模糊只在 Android 12（API 31，RenderEffect）及以上；
 * 「自动」时低内存机和省电模式也不开，退回假玻璃。纯函数，方便单测。
 */
object GlassBlurPolicy {
    const val MIN_SDK = 31

    fun enabled(sdk: Int, lowRamDevice: Boolean, powerSave: Boolean, mode: GlassBlurMode): Boolean {
        if (sdk < MIN_SDK) return false
        return when (mode) {
            GlassBlurMode.OFF -> false
            GlassBlurMode.ON -> true
            GlassBlurMode.AUTO -> !lowRamDevice && !powerSave
        }
    }
}

/**
 * [T-glass-theme] 页面底：底色 + 几团柔光。画一次缓存，尺寸变了才重算；整块不透明，
 * 页面切换时不会透出下一页。
 */
fun Modifier.glassBackdrop(dark: Boolean): Modifier = drawWithCache {
    val base = if (dark) GlassTokens.PageDark else GlassTokens.PageLight
    val span = maxOf(size.width, size.height)
    val brushes = GlassTokens.glows(dark).map { g ->
        Brush.radialGradient(
            colors = listOf(g.color, g.color.copy(alpha = 0f)),
            center = Offset(size.width * g.x, size.height * g.y),
            radius = (span * g.radius).coerceAtLeast(1f),
        )
    }
    onDrawBehind {
        drawRect(base)
        brushes.forEach { drawRect(it) }
    }
}

/**
 * [T-glass-theme] 玻璃面板：轻阴影 + 半透明填充 + 细描边 + 顶边高光。
 * 放在 [glassBackdrop] 或内容上面才看得出透；不做模糊（真模糊另行按 [GlassBlurPolicy] 开）。
 */
fun Modifier.glassPanel(
    dark: Boolean,
    shape: Shape = RoundedCornerShape(16.dp),
    prominent: Boolean = false,
): Modifier = this
    .shadow(
        elevation = if (prominent) 8.dp else 3.dp,
        shape = shape,
        clip = false,
        ambientColor = GlassTokens.shadow(dark),
        spotColor = GlassTokens.shadow(dark),
    )
    .clip(shape)
    .background(GlassTokens.fill(dark, prominent))
    .border(GlassTokens.HairlineWidth, GlassTokens.hairline(dark), shape)
    .drawWithContent {
        drawContent()
        val inset = 12.dp.toPx().coerceAtMost(size.width / 4f)
        val y = GlassTokens.HairlineWidth.toPx()
        drawLine(
            color = GlassTokens.highlight(dark),
            start = Offset(inset, y),
            end = Offset(size.width - inset, y),
            strokeWidth = 1.dp.toPx(),
        )
    }
