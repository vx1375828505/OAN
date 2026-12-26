package com.ai.assistance.quro.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import com.ai.assistance.quro.ProductionSources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [T-glass-theme] Frosted glass is the default theme (design reference: Codex
 * Host), light and dark; replaces the [T-paper-app-theme] 宣纸 default.
 */
class GlassThemeTest {

    private fun contrast(fg: Color, bg: Color): Double {
        val a = fg.compositeOver(bg).luminance() + 0.05
        val b = bg.luminance() + 0.05
        return (maxOf(a, b) / minOf(a, b)).toDouble()
    }

    @Test
    fun `material colours are the glass page and blue accent`() {
        val light = glassColorScheme(dark = false)
        assertEquals(GlassTokens.PageLight, light.background)
        assertEquals(GlassTokens.PageLight, light.surface)
        assertEquals(GlassTokens.AccentLight, light.primary)
        val dark = glassColorScheme(dark = true)
        assertEquals(GlassTokens.PageDark, dark.background)
        assertEquals(GlassTokens.AccentDark, dark.primary)
    }

    @Test
    fun `material slots stay opaque so dialogs and page transitions never see through`() {
        for (dark in listOf(false, true)) {
            val s = glassColorScheme(dark)
            listOf(
                s.background, s.surface, s.surfaceVariant, s.surfaceContainerLowest, s.surfaceContainerLow,
                s.surfaceContainer, s.surfaceContainerHigh, s.surfaceContainerHighest, s.primary,
            ).forEach { assertEquals("dark=$dark", 1f, it.alpha) }
        }
    }

    @Test
    fun `chat page and material page are the same glass page`() {
        assertEquals(glassColorScheme(false).background, glassChatPalette(false).background)
        assertEquals(glassColorScheme(true).background, glassChatPalette(true).background)
        assertTrue(!glassChatPalette(false).isDark && glassChatPalette(true).isDark)
    }

    @Test
    fun `text stays readable on glass`() {
        for (dark in listOf(false, true)) {
            val p = glassChatPalette(dark)
            val s = glassColorScheme(dark)
            assertTrue("primary text, dark=$dark", contrast(p.primaryText, p.background) >= 12.0)
            assertTrue("secondary text, dark=$dark", contrast(p.secondaryText, p.background) >= 4.5)
            assertTrue("text on user bubble, dark=$dark", contrast(p.primaryText, p.userBubble) >= 7.0)
            assertTrue("links, dark=$dark", contrast(p.link, p.background) >= 4.5)
            assertTrue("accent on page, dark=$dark", contrast(s.primary, s.background) >= 4.5)
            assertTrue("on accent, dark=$dark", contrast(s.onPrimary, s.primary) >= 4.5)
            assertTrue("variant text, dark=$dark", contrast(s.onSurfaceVariant, s.background) >= 4.5)
        }
    }

    @Test
    fun `real blur only from Android 12, and auto skips low end and power save`() {
        assertFalse(GlassBlurPolicy.enabled(30, false, false, GlassBlurMode.ON))
        assertTrue(GlassBlurPolicy.enabled(31, false, false, GlassBlurMode.AUTO))
        assertFalse(GlassBlurPolicy.enabled(34, true, false, GlassBlurMode.AUTO))
        assertFalse(GlassBlurPolicy.enabled(34, false, true, GlassBlurMode.AUTO))
        assertTrue(GlassBlurPolicy.enabled(34, true, true, GlassBlurMode.ON))
        assertFalse(GlassBlurPolicy.enabled(34, false, false, GlassBlurMode.OFF))
    }

    @Test
    fun `T-glass-blur - setting round-trips and unknown values fall back to automatic`() {
        for (m in GlassBlurMode.values()) assertEquals(m, GlassBlurPrefs.fromInt(GlassBlurPrefs.toInt(m)))
        assertEquals(GlassBlurMode.AUTO, GlassBlurPrefs.fromInt(7))
        assertEquals(0, GlassBlurPrefs.toInt(GlassBlurMode.AUTO))
    }

    @Test
    fun `T-glass-blur - drawer blurs the chat behind it only when the policy allows`() {
        val shell = ProductionSources.read("ui/navigation/PhoneDrawerShell.kt")
        assertTrue(shell.contains("rememberHazeState(blurEnabled = blurOn)"))
        assertTrue(shell.contains("Modifier.hazeSource(haze).glassBackdrop(dark) else Modifier"))
        assertTrue(shell.contains("GlassHazeStyles.panel(dark)"))
        assertTrue(shell.contains("Modifier.glassBackdrop(dark)"))
        val blur = ProductionSources.read("ui/theme/GlassBlur.kt")
        assertTrue(blur.contains("GlassBlurPolicy.enabled(Build.VERSION.SDK_INT, lowRam, powerSave"))
        assertTrue(ProductionSources.read("ui/settings/AppearanceScreen.kt").contains("GlassBlurPrefs.set("))
    }

    @Test
    fun `the app theme, the export, the novel pages and the first frame all use glass`() {
        val theme = ProductionSources.read("ui/theme/Theme.kt")
        assertTrue(theme.contains("val colorScheme = glassColorScheme(darkTheme)"))
        assertTrue(theme.contains("val chatPalette = glassChatPalette(darkTheme)"))
        assertTrue(theme.contains("LocalChatPalette provides glassChatPalette(darkTheme),"))
        val export = ProductionSources.read("ui/chat/share/ChatExportRenderer.kt")
        assertTrue(export.contains("glassChatPalette(options.dark).background"))
        val novel = ProductionSources.read("ui/novel/NovelTheme.kt")
        assertFalse("novel pages no longer swap in paper", novel.contains("novelColorScheme(base, dark) }"))
        val res = ProductionSources.resDir
        assertTrue(java.io.File(res, "values/themes.xml").readText().contains("@color/glass_light"))
        assertTrue(java.io.File(res, "values-night/themes.xml").readText().contains("@color/glass_dark"))
        val colors = java.io.File(res, "values/colors_glass.xml").readText()
        assertTrue(colors.contains("#FFF3F5F8") && colors.contains("#FF151517"))
        assertTrue(ProductionSources.read("ui/chat/ChatScreen.kt").contains("Modifier.glassBackdrop(ChatColors.isDark)"))
        assertTrue(ProductionSources.read("ui/chat/ChatScreen.kt").contains("[T-ui-rework] Phone chat uses a flat page."))
        assertTrue(ProductionSources.read("ui/sessions/SessionListScreen.kt").contains("modifier = if (phoneDrawer != null) Modifier else Modifier.glassBackdrop(ChatColors.isDark),"))
    }
}
