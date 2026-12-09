package com.ai.assistance.quro.core.novel

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** [T-novel-book-rules] 本书规矩：读哪个文件、怎么放进提示、太长怎么截。 */
class NovelBookRulesTest {

    private fun book(): File = Files.createTempDirectory("rules").toFile().apply { deleteOnExit() }

    @Test
    fun `project iron rules file wins`() {
        val b = book()
        File(b, "01_项目中枢").mkdirs()
        File(b, "01_项目中枢/005_项目核心.md").writeText("核心")
        File(b, "00_项目铁律.md").writeText("铁律")
        assertEquals("00_项目铁律.md", NovelBookRules.rulesFileOf(b)?.name)
    }

    @Test
    fun `falls back to project core in the hub folder`() {
        val b = book()
        File(b, "000_项目中枢").mkdirs()
        File(b, "000_项目中枢/005_项目核心.md").writeText("核心")
        assertEquals("005_项目核心.md", NovelBookRules.rulesFileOf(b)?.name)
        assertNull(NovelBookRules.rulesFileOf(book()))
    }

    @Test
    fun `block wraps the text and blank files add nothing`() {
        val block = NovelBookRules.promptBlock("00_项目铁律.md", "不写感情线", null)!!
        assertTrue(block.startsWith("<book_rules"))
        assertTrue(block.contains("不写感情线"))
        assertTrue(block.trimEnd().endsWith("</book_rules>"))
        assertNull(NovelBookRules.promptBlock("00_项目铁律.md", "  \n ", null))
    }

    @Test
    fun `long rules are cut and point to the full file`() {
        val long = "字".repeat(NovelBookRules.MAX_CHARS + 50)
        val block = NovelBookRules.promptBlock("00_项目铁律.md", long, "/var/minis/mounts/小说/书/00_项目铁律.md")!!
        assertTrue(block.contains("后面还有 50 字"))
        assertTrue(block.contains("/var/minis/mounts/小说/书/00_项目铁律.md"))
    }
}
