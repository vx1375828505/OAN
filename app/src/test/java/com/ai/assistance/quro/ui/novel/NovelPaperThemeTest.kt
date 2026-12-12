package com.ai.assistance.quro.ui.novel

import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** [T-novel-paper-theme] [T-novel-bookshelf] 宣纸主题换了哪些槽位、书封取色和首字。 */
class NovelPaperThemeTest {

    @Test
    fun lightSchemeUsesPaperAndCinnabar() {
        val base = lightColorScheme()
        val s = novelColorScheme(base, dark = false)
        assertEquals(NovelPaperLight, s.background)
        assertEquals(NovelPaperLight, s.surface)
        assertEquals(NovelInk.cinnabarLight, s.primary)
        // 没换的槽位原样继承（字色、错误色）
        assertEquals(base.onSurface, s.onSurface)
        assertEquals(base.error, s.error)
    }

    @Test
    fun darkSchemeUsesWarmBlackAndLightCinnabar() {
        val base = darkColorScheme()
        val s = novelColorScheme(base, dark = true)
        assertEquals(NovelPaperDark, s.background)
        assertEquals(NovelInk.cinnabarDark, s.primary)
        assertEquals(base.onSurface, s.onSurface)
    }

    @Test
    fun coverColorIsStablePerTitle() {
        val a = NovelInk.coverColor("最后的任务")
        assertEquals(a, NovelInk.coverColor("最后的任务"))
        assertTrue(NovelInk.coverPalette.contains(a))
        assertEquals(NovelInk.coverPalette.first(), NovelInk.coverColor(""))
    }

    @Test
    fun coverGlyphSkipsPunctuation() {
        assertEquals("最", coverGlyph("《最后的任务》"))
        assertEquals("T", coverGlyph("the end"))
        assertEquals("书", coverGlyph("《》"))
    }
}
