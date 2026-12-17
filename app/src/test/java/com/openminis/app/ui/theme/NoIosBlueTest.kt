package com.ai.assistance.quro.ui.theme

import com.ai.assistance.quro.ProductionSources
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * [T-oan-glass-colors] The old iOS system blues (#007AFF / #0A84FF and two
 * near-copies) were hardcoded in ~65 places and ignored the glass theme. Only
 * the base iOS palettes in ChatColors.kt may still name them (the glass
 * palettes override those slots); everything else takes the theme accent.
 */
class NoIosBlueTest {

    private val banned = Regex("""Color\(0x[Ff]{2}(007AFF|0A84FF|3478F6|2196F3|1976D2)\)""")

    @Test
    fun noHardcodedIosBlueOutsideTheBasePalette() {
        val root = ProductionSources.mainRoot() ?: return
        val hits = root.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .filter { it.relativeTo(root).path.replace(File.separatorChar, '/') != "ui/theme/ChatColors.kt" }
            .flatMap { f -> f.readLines().mapIndexedNotNull { i, l -> if (banned.containsMatchIn(l)) "${f.name}:${i + 1}" else null } }
            .toList()
        assertTrue("hardcoded iOS blue left: $hits", hits.isEmpty())
    }

    @Test
    fun accentAnyReadsOnBothPages() {
        assertTrue(contrast(GlassTokens.AccentAny, GlassTokens.PageLight) >= 3.5)
        assertTrue(contrast(GlassTokens.AccentAny, GlassTokens.PageDark) >= 3.5)
    }

    private fun lum(c: androidx.compose.ui.graphics.Color): Double {
        fun f(v: Float): Double = if (v <= 0.03928f) v / 12.92 else Math.pow((v + 0.055) / 1.055, 2.4)
        return 0.2126 * f(c.red) + 0.7152 * f(c.green) + 0.0722 * f(c.blue)
    }

    private fun contrast(a: androidx.compose.ui.graphics.Color, b: androidx.compose.ui.graphics.Color): Double {
        val (lo, hi) = listOf(lum(a), lum(b)).sorted()
        return (hi + 0.05) / (lo + 0.05)
    }
}
