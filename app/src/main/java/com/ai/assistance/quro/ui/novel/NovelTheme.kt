package com.ai.assistance.quro.ui.novel

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import com.ai.assistance.quro.ui.theme.ChatColors

/**
 * [T-novel-paper-theme] 小说页的「宣纸墨韵」主题层。
 *
 * ## 为什么要这一层
 * 宣纸底色（[NovelPaperLight] / [NovelPaperDark]）和朱砂主色（[NovelAccent]）早就定了，
 * 但小说页大多套的是基座的 `SettingsScaffold`，它的页面底、顶栏底读的是
 * `MaterialTheme.colorScheme.background`（iOS 灰 #F2F2F7 / 纯黑）；对话框里的「取消」、
 * 进度条、开关、输入框聚焦线、选中文字的底色读的是 `colorScheme.primary`（基座蓝）。
 * 结果是：令牌写着宣纸朱砂，屏幕上大半还是灰底蓝键，同一个对话框里确认键朱砂、取消键蓝色。
 *
 * ## 做法
 * 不改基座组件，只在小说路由外面再包一层 [MaterialTheme]，把色板里几个槽位换成宣纸墨韵：
 * - `background` / `surface` → 宣纸底，页面和顶栏跟着变暖；
 * - `primary` 一族 → 朱砂，所有 Material 组件（按钮、进度、开关、滑块、光标、选区）一次统一；
 * - `surfaceContainer*` / `outline*` → 同一明度下略带暖色的版本，弹窗、底部抽屉不再是冷白冷灰。
 * 字体、形状、`LocalChatPalette` 原样继承；聊天、设置等基座页面完全不受影响。
 *
 * ## 深浅色
 * 读 App 内主题（[ChatColors.isDark]），不读系统：用户可以在「外观」里选跟系统不一样的主题。
 */
@Composable
fun NovelPaperTheme(content: @Composable () -> Unit) {
    val base = MaterialTheme.colorScheme
    val dark = ChatColors.isDark
    val scheme = remember(base, dark) { novelColorScheme(base, dark) }
    MaterialTheme(
        colorScheme = scheme,
        shapes = MaterialTheme.shapes,
        typography = MaterialTheme.typography,
        content = content,
    )
}

/** 纯函数，方便单测钉住「哪些槽位换了、哪些没换」。 */
internal fun novelColorScheme(base: ColorScheme, dark: Boolean): ColorScheme =
    if (dark) {
        base.copy(
            primary = NovelInk.cinnabarDark,
            onPrimary = Color(0xFF3B0A02),
            primaryContainer = Color(0xFF5C2419),
            onPrimaryContainer = Color(0xFFFFDAD2),
            inversePrimary = NovelInk.cinnabarLight,
            surfaceTint = NovelInk.cinnabarDark,
            background = NovelPaperDark,
            surface = NovelPaperDark,
            surfaceContainerLowest = NovelPaperDark,
            surfaceContainerLow = Color(0xFF1E1B19),
            surfaceContainer = Color(0xFF221F1C),
            surfaceContainerHigh = Color(0xFF2B2724),
            surfaceContainerHighest = Color(0xFF35302C),
            surfaceVariant = Color(0xFF1E1B19),
            outline = Color(0xFF3D3733),
            outlineVariant = Color(0xFF3D3733),
        )
    } else {
        base.copy(
            primary = NovelInk.cinnabarLight,
            onPrimary = Color.White,
            primaryContainer = Color(0xFFF6DDD6),
            onPrimaryContainer = Color(0xFF5A1A0F),
            inversePrimary = NovelInk.cinnabarDark,
            surfaceTint = NovelInk.cinnabarLight,
            background = NovelPaperLight,
            surface = NovelPaperLight,
            surfaceContainerLowest = NovelPaperLight,
            surfaceContainerLow = Color(0xFFFFFDFA),
            surfaceContainer = Color(0xFFFFFDFA),
            surfaceContainerHigh = Color(0xFFFBF8F3),
            surfaceContainerHighest = Color(0xFFF3EFE8),
            surfaceVariant = Color(0xFFFFFDFA),
            outline = Color(0xFFDCD5CB),
            outlineVariant = Color(0xFFDCD5CB),
        )
    }

/**
 * 墨色板：书封、骨架屏、空状态墨圈共用。全部是去饱和的国画颜料色，
 * 放在宣纸底上不抢正文；亮暗同一组（书封上的字永远是白色，所以都取中低明度）。
 */
object NovelInk {
    val cinnabarLight = Color(0xFFB5402E)
    val cinnabarDark = Color(0xFFE5735F)

    /** 书封底色：朱砂、黛蓝、石青、赭石、松绿、藤紫、墨灰、胭脂。 */
    val coverPalette: List<Color> = listOf(
        Color(0xFFA9452F),
        Color(0xFF3F5A78),
        Color(0xFF2F6F73),
        Color(0xFF8C6239),
        Color(0xFF4E6B45),
        Color(0xFF6A4E7A),
        Color(0xFF4A4644),
        Color(0xFF9B3B55),
    )

    /** 按书名稳定取一种颜色：同一本书每次打开都是同一个封面。 */
    fun coverColor(key: String): Color {
        if (key.isEmpty()) return coverPalette.first()
        var h = 0
        key.forEach { h = 31 * h + it.code }
        val idx = ((h % coverPalette.size) + coverPalette.size) % coverPalette.size
        return coverPalette[idx]
    }
}
