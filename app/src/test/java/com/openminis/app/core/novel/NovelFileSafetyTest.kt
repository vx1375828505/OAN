package com.ai.assistance.quro.core.novel

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** [T-audit] 写书文件的两条底线：原子顶替、按真实路径判断在不在书里。 */
class NovelFileSafetyTest {

    private fun tmp(): File = Files.createTempDirectory("nfs").toFile().apply { deleteOnExit() }

    @Test
    fun `replaceText overwrites and leaves no temp file behind`() {
        val dir = tmp()
        val f = File(dir, "第001章：甲.txt").apply { writeText("旧") }
        NovelFileSafety.replaceText(f, "新的正文")
        assertEquals("新的正文", f.readText())
        assertEquals("只剩这一章，没有临时文件", listOf(f.name), dir.list()!!.toList())
    }

    @Test
    fun `replaceText creates a missing file`() {
        val dir = tmp()
        val f = File(dir, "子目录/a.json")
        NovelFileSafety.replaceText(f, "{}")
        assertEquals("{}", f.readText())
    }

    @Test
    fun `replaceText failure keeps the original`() {
        val dir = tmp()
        // 目标是一个非空目录：换名必然失败，原内容（目录和里面的文件）必须原样还在。
        val target = File(dir, "正文").apply { mkdirs() }
        val inner = File(target, "第001章.txt").apply { writeText("原稿") }
        val failed = runCatching { NovelFileSafety.replaceText(target, "x") }.isFailure
        assertTrue(failed)
        assertEquals("原稿", inner.readText())
        assertEquals("失败后不留临时文件", listOf("正文"), dir.list()!!.toList())
    }

    @Test
    fun `isInside follows dot dot`() {
        val book = tmp()
        val rules = File(book, "项目中枢").apply { mkdirs() }
        assertTrue(NovelFileSafety.isInside(rules, File(rules, "写文规则/a.md")))
        assertFalse(NovelFileSafety.isInside(rules, File(rules, "../正文/第001章.txt")))
        assertFalse("同名前缀的兄弟目录不算", NovelFileSafety.isInside(rules, File(book, "项目中枢2/a.md")))
    }

    @Test
    fun `uniqueFile never returns an existing name`() {
        val dir = tmp()
        File(dir, "a.txt").writeText("1")
        File(dir, "a_2.txt").writeText("2")
        assertEquals("a_3.txt", NovelFileSafety.uniqueFile(dir, "a", "txt").name)
    }
}
