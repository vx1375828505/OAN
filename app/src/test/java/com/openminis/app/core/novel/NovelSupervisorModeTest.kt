package com.openminis.app.core.novel

import com.ai.assistance.quro.core.novel.NovelSupervisorMode
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** [T-novel-supervisor] 总管模式：正文只能从 草稿/ 搬进来；常驻提示带上技能全文。 */
class NovelSupervisorModeTest {

    private fun book(): File = Files.createTempDirectory("sup").toFile().apply {
        deleteOnExit()
        File(this, "正文").mkdirs()
        File(this, "草稿/第012章").mkdirs()
    }

    @Test
    fun `files under the draft folder are accepted`() {
        val dir = book()
        val f = File(dir, "草稿/第012章_初稿.txt").apply { writeText("稿") }
        val nested = File(dir, "草稿/第012章/二稿.txt").apply { writeText("稿") }
        assertTrue(NovelSupervisorMode.isDraftFile(dir, f))
        assertTrue(NovelSupervisorMode.isDraftFile(dir, nested))
    }

    @Test
    fun `files elsewhere or escaping the draft folder are refused`() {
        val dir = book()
        val outside = File(dir, "临时.txt").apply { writeText("x") }
        val escape = File(dir, "草稿/../临时.txt")
        val sibling = File(dir, "草稿备份/稿.txt").apply { parentFile.mkdirs(); writeText("x") }
        assertFalse(NovelSupervisorMode.isDraftFile(dir, outside))
        assertFalse(NovelSupervisorMode.isDraftFile(dir, escape))
        assertFalse(NovelSupervisorMode.isDraftFile(dir, sibling))
        assertFalse("草稿目录本身不是文件", NovelSupervisorMode.isDraftFile(dir, File(dir, "草稿")))
    }

    @Test
    fun `new template draft folder 05_草稿 is accepted`() {
        val dir = Files.createTempDirectory("sup2").toFile().apply { deleteOnExit() }
        File(dir, "05_草稿").mkdirs()
        val f = File(dir, "05_草稿/第003章_初稿.txt").apply { writeText("稿") }
        val outside = File(dir, "03_正文/第003章.txt").apply { parentFile.mkdirs(); writeText("x") }
        assertTrue(NovelSupervisorMode.isDraftFile(dir, f))
        assertFalse(NovelSupervisorMode.isDraftFile(dir, outside))
    }

    @Test
    fun `prompt block wraps the skill body`() {
        val block = NovelSupervisorMode.promptBlock("\n# 总管模式\n只拆活派活\n")
        assertTrue(block.startsWith("<supervisor_mode>"))
        assertTrue(block.endsWith("</supervisor_mode>"))
        assertTrue(block.contains("只拆活派活"))
    }
}
