package com.ai.assistance.quro.tools

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * [T-audit] 绑定工作区自动铺的模板用 `000_项目中枢`，工具以前只认 `项目中枢` / `01_项目中枢`，
 * 新书查规则落空、记剧情记忆还会另建一份。三种名字都得认。
 */
class NovelTemplateDirNamesTest {

    private fun book(vararg dirs: String): File =
        Files.createTempDirectory("tpl").toFile().apply {
            deleteOnExit()
            dirs.forEach { File(this, it).mkdirs() }
        }

    @Test
    fun `template hub folder is found`() {
        val b = book("000_项目中枢")
        assertEquals("000_项目中枢", NovelTools.resolveDir(b, NovelTools.RULE_DIR).name)
    }

    @Test
    fun `unnumbered name still wins when present`() {
        val b = book("项目中枢", "000_项目中枢")
        assertEquals("项目中枢", NovelTools.resolveDir(b, NovelTools.RULE_DIR).name)
    }

    @Test
    fun `old numbered library still works`() {
        val b = book("01_项目中枢", "03_正文")
        assertEquals("01_项目中枢", NovelTools.resolveDir(b, NovelTools.RULE_DIR).name)
        assertEquals("03_正文", NovelTools.resolveDir(b, NovelTools.TEXT_DIR).name)
    }

    @Test
    fun `rules kept one level deeper are still found by name`() {
        val b = book("01_项目中枢/文章精修规则/_专项规则字典")
        val rule = File(b, "01_项目中枢/文章精修规则/_专项规则字典/072_文风.md").apply { writeText("文风") }
        assertEquals(rule.canonicalPath, NovelEnhanceSupport.findRuleFile(b, "072_文风.md")?.canonicalPath)
        assertEquals(null, NovelEnhanceSupport.findRuleFile(b, "../../别处.md"))
    }
}
