package com.openminis.app.core.novel

import com.ai.assistance.quro.core.novel.NovelPacks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** [T-novel-packs] 写作插件包：装不覆盖、清单记在书里、卸载只挪没改过的文件。 */
class NovelPacksTest {

    private fun book(): File = Files.createTempDirectory("pack").toFile().apply {
        deleteOnExit()
        File(this, "01_项目中枢").mkdirs()
        File(this, "03_正文").mkdirs()
    }

    private val pack = NovelPacks.find("xuanyi")!!

    @Test
    fun `every pack names only genre skills and has shortcuts`() {
        assertEquals(5, NovelPacks.ALL.size)
        NovelPacks.ALL.forEach { p ->
            assertTrue(p.id, p.skillIds.isNotEmpty() && p.skillIds.all { it.startsWith("genre-") })
            assertTrue(p.id, p.shortcuts.isNotEmpty())
        }
        assertEquals(NovelPacks.ALL.size, NovelPacks.ALL.map { it.id }.toSet().size)
    }

    @Test
    fun `install writes shortcuts and a manifest without overwriting`() {
        val dir = book()
        val mine = File(dir, "01_项目中枢/快捷指令/查线索.md").apply { parentFile.mkdirs(); writeText("我自己的") }
        val r = NovelPacks.install(dir, pack)
        assertEquals("我自己的", mine.readText())
        assertEquals(listOf("01_项目中枢/快捷指令/查线索.md"), r.skipped)
        assertTrue(File(dir, "01_项目中枢/快捷指令/反转复盘.md").isFile)
        assertEquals(listOf(pack), NovelPacks.installed(dir))
        val manifest = File(dir, "01_项目中枢/插件包/悬疑.md").readText()
        assertEquals(listOf("01_项目中枢/快捷指令/反转复盘.md"), NovelPacks.parseFiles(manifest))
    }

    @Test
    fun `uninstall archives unchanged files and keeps edited ones`() {
        val dir = book()
        NovelPacks.install(dir, pack)
        val edited = File(dir, "01_项目中枢/快捷指令/查线索.md").apply { appendText("我加的一句") }
        val untouched = File(dir, "01_项目中枢/快捷指令/反转复盘.md")
        val r = NovelPacks.uninstall(dir, pack)
        assertTrue(edited.isFile)
        assertFalse(untouched.exists())
        assertEquals(listOf("01_项目中枢/快捷指令/查线索.md"), r.skipped)
        assertTrue(File(dir, "99_历史归档/插件包/悬疑/反转复盘.md").isFile)
        assertTrue(File(dir, "99_历史归档/插件包/悬疑/悬疑.md").isFile)
        assertTrue(NovelPacks.installed(dir).isEmpty())
    }
}
