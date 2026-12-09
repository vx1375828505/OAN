package com.ai.assistance.quro.core.novel

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** [T-novel-shortcuts] 写作快捷指令：书里的覆盖内置的，{{输入}} 换成用户已经写的字。 */
class NovelShortcutsTest {

    private fun book(): File = Files.createTempDirectory("sc").toFile().apply { deleteOnExit() }

    @Test
    fun `book shortcuts come from the hub folder and override built ins`() {
        val b = book()
        val dir = File(b, "01_项目中枢/快捷指令").apply { mkdirs() }
        File(dir, "写下一章.md").writeText("# 我的写法\n先列三个备选开头。{{输入}}")
        File(dir, "查错字.md").writeText("把 {{输入}} 的错别字挑出来")
        File(dir, "空的.md").writeText("   ")
        val book = NovelShortcuts.fromBook(b)
        assertEquals(setOf("写下一章", "查错字"), book.map { it.name }.toSet())
        assertEquals(2, book.size)
        assertEquals("我的写法", book.first { it.name == "写下一章" }.subtitle)
        val all = NovelShortcuts.merged(book)
        assertEquals(1, all.count { it.name == "写下一章" })
        assertFalse(all.first { it.name == "写下一章" }.builtIn)
        assertTrue(all.any { it.name == "去AI味" && it.builtIn })
    }

    @Test
    fun `input placeholder takes what the user already typed`() {
        val sc = NovelShortcuts.Shortcut("查错字", "", "把 {{输入}} 的错别字挑出来", builtIn = false)
        assertEquals("把 第12章 的错别字挑出来", NovelShortcuts.expand(sc, " 第12章 "))
        assertEquals("把  的错别字挑出来", NovelShortcuts.expand(sc, null))
        val plain = NovelShortcuts.Shortcut("审", "", "审一遍", builtIn = false)
        assertEquals("审一遍\n\n第3章", NovelShortcuts.expand(plain, "第3章"))
        assertEquals("审一遍", NovelShortcuts.expand(plain, ""))
    }

    @Test
    fun `no shortcut folder means only built ins`() {
        assertTrue(NovelShortcuts.fromBook(book()).isEmpty())
        assertEquals(NovelShortcuts.BUILT_IN.size, NovelShortcuts.merged(emptyList()).size)
    }
}
