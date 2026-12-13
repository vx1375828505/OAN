package com.ai.assistance.quro.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import com.ai.assistance.quro.ProductionSources
import com.ai.assistance.quro.ui.novel.NovelInk
import com.ai.assistance.quro.ui.novel.NovelPaperDark
import com.ai.assistance.quro.ui.novel.NovelPaperLight
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** [T-paper-app-theme] 聊天和设置页与小说页同一套宣纸墨韵。 */
class PaperAppThemeTest {

    private fun contrast(fg: Color, bg: Color): Double {
        val a = fg.compositeOver(bg).luminance() + 0.05
        val b = bg.luminance() + 0.05
        return (maxOf(a, b) / minOf(a, b)).toDouble()
    }

    @Test
    fun `material colours are the novel pages' paper and cinnabar`() {
        val light = paperColorScheme(dark = false)
        assertEquals(NovelPaperLight, light.background)
        assertEquals(NovelPaperLight, light.surface)
        assertEquals(NovelInk.cinnabarLight, light.primary)
        val dark = paperColorScheme(dark = true)
        assertEquals(NovelPaperDark, dark.background)
        assertEquals(NovelInk.cinnabarDark, dark.primary)
    }

    @Test
    fun `chat page and material page are the same paper`() {
        assertEquals(paperColorScheme(false).background, paperChatPalette(false).background)
        assertEquals(paperColorScheme(true).background, paperChatPalette(true).background)
        assertTrue(!paperChatPalette(false).isDark && paperChatPalette(true).isDark)
    }

    @Test
    fun `text stays readable on paper`() {
        for (dark in listOf(false, true)) {
            val p = paperChatPalette(dark)
            assertTrue("primary text, dark=$dark", contrast(p.primaryText, p.background) >= 12.0)
            assertTrue("secondary text, dark=$dark", contrast(p.secondaryText, p.background) >= 4.5)
            assertTrue("text on user bubble, dark=$dark", contrast(p.primaryText, p.userBubble) >= 7.0)
            assertTrue("links, dark=$dark", contrast(p.link, p.background) >= 4.5)
        }
    }

    @Test
    fun `the app theme, the export and the first frame all use paper`() {
        val theme = ProductionSources.read("ui/theme/Theme.kt")
        assertTrue(theme.contains("val colorScheme = paperColorScheme(darkTheme)"))
        assertTrue(theme.contains("val chatPalette = paperChatPalette(darkTheme)"))
        assertTrue(theme.contains("LocalChatPalette provides paperChatPalette(darkTheme),"))
        val export = ProductionSources.read("ui/chat/share/ChatExportRenderer.kt")
        assertTrue(export.contains("paperChatPalette(options.dark).background"))
        val res = ProductionSources.resDir
        assertTrue(java.io.File(res, "values/themes.xml").readText().contains("@color/paper_light"))
        assertTrue(java.io.File(res, "values-night/themes.xml").readText().contains("@color/paper_dark"))
    }
}
