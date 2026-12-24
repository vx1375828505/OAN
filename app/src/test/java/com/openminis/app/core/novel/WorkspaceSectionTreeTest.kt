package com.openminis.app.core.novel

import com.ai.assistance.quro.core.novel.WorkspaceSectionTree
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * [T-novel-workspace-sections] 板块页目录树：排序、正文只做指针、词库只读、路径不能逃出书目录。
 */
class WorkspaceSectionTreeTest {

    private fun book(): File = Files.createTempDirectory("book").toFile().apply {
        deleteOnExit()
        File(this, "正文").mkdirs()
        File(this, "正文/第001章：开端.txt").writeText("正文内容")
        File(this, "000_项目中枢/词造数据库").mkdirs()
        File(this, "000_项目中枢/词造数据库/016_热梗词库.md").writeText("- 梗")
        File(this, "000_项目中枢/005_项目核心.md").writeText("核心")
        File(this, "000_项目中枢/写文规则").mkdirs()
        File(this, "000_项目中枢/写文规则/012_场景卡_写新章.md").writeText("卡")
        File(this, "001_核心资料库/卷纲").mkdirs()
        File(this, "001_核心资料库/卷纲/031_总卷纲.md").writeText("纲")
        File(this, ".hidden").writeText("x")
        File(this, "封面.png").writeBytes(byteArrayOf(1, 2, 3))
    }

    @Test
    fun `top level is sorted by number, directories first, hidden files skipped`() {
        val names = WorkspaceSectionTree.build(book()).map { it.name }
        assertEquals(listOf("000_项目中枢", "001_核心资料库", "正文", "封面.png"), names)
    }

    @Test
    fun `text dir is only a pointer and lists no chapters`() {
        val text = WorkspaceSectionTree.build(book()).first { it.name == "正文" }
        assertTrue(text.isTextDir)
        assertTrue("正文由章节目录页负责，这里不该重复列章节", text.children.isEmpty())
    }

    @Test
    fun `lexicon section and its files are read only, others are not`() {
        val hub = WorkspaceSectionTree.build(book()).first { it.name == "000_项目中枢" }
        assertFalse(hub.readOnly)
        val lexicon = hub.children.first { it.name == "词造数据库" }
        assertTrue(lexicon.readOnly)
        assertTrue(lexicon.children.single().readOnly)
        assertFalse(hub.children.first { it.name == "写文规则" }.readOnly)
    }

    @Test
    fun `inside a directory folders come before files`() {
        val hub = WorkspaceSectionTree.build(book()).first { it.name == "000_项目中枢" }
        assertEquals(listOf("写文规则", "词造数据库", "005_项目核心.md"), hub.children.map { it.name })
    }

    @Test
    fun `text files are viewable, images are not`() {
        val tree = WorkspaceSectionTree.build(book())
        assertFalse(tree.first { it.name == "封面.png" }.viewable)
        val core = tree.first { it.name == "000_项目中枢" }.children.first { it.name == "005_项目核心.md" }
        assertTrue(core.viewable)
        assertEquals("000_项目中枢/005_项目核心.md", core.relativePath)
    }

    @Test
    fun `resolveInside finds files in the book and refuses escapes`() {
        val dir = book()
        assertNotNull(WorkspaceSectionTree.resolveInside(dir, "000_项目中枢/005_项目核心.md"))
        assertNull(WorkspaceSectionTree.resolveInside(dir, "../outside.md"))
        assertNull(WorkspaceSectionTree.resolveInside(dir, "000_项目中枢/../../outside.md"))
        assertNull(WorkspaceSectionTree.resolveInside(dir, "/etc/hosts"))
        assertNull("目录不是文件，不能当资料打开", WorkspaceSectionTree.resolveInside(dir, "000_项目中枢"))
        assertNull(WorkspaceSectionTree.resolveInside(dir, ""))
    }

    @Test
    fun `missing project dir gives an empty tree`() {
        assertTrue(WorkspaceSectionTree.build(File("/no/such/dir/for/test")).isEmpty())
    }

    @Test
    fun `symlinked directory is skipped without exposing outside metadata`() {
        val dir = book()
        val outside = Files.createTempDirectory("outside").toFile().apply { deleteOnExit() }
        File(outside, "机密设定.md").writeText("书外内容")
        val link = File(dir, "外链目录")
        val created = runCatching { Files.createSymbolicLink(link.toPath(), outside.toPath()) }.isSuccess
        if (!created) return
        val names = WorkspaceSectionTree.build(dir).map { it.name }
        assertFalse(names.contains("外链目录"))
    }

    @Test
    fun `root level truncation is indicated instead of looking complete`() {
        val dir = Files.createTempDirectory("many").toFile().apply { deleteOnExit() }
        File(dir, "正文").mkdirs()
        repeat(WorkspaceSectionTree.MAX_CHILDREN + 5) { i ->
            File(dir, "文件%04d.md".format(i)).writeText("x")
        }
        val tree = WorkspaceSectionTree.build(dir)
        assertTrue(tree.last().truncated)
        assertTrue(tree.last().name.contains("未显示"))
    }
}
