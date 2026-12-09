package com.ai.assistance.quro.tools

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** [T-novel-template-v2] 数据库维护目录移除后，词库账本放项目中枢根下；旧账本还在就接着用。 */
class NovelLexiconLedgerTest {

    private fun book(): File = Files.createTempDirectory("lex").toFile().apply { deleteOnExit() }

    @Test
    fun `new books keep the ledger next to the lexicon folder`() {
        val dir = book()
        File(dir, "01_项目中枢/词造数据库").mkdirs()
        assertEquals(File(dir, "01_项目中枢/词库使用记录.md"), NovelLexiconTool.ledgerFile(dir))
    }

    @Test
    fun `an existing legacy ledger is reused`() {
        val dir = book()
        File(dir, "01_项目中枢/词造数据库").mkdirs()
        val old = File(dir, "08_数据库维护/词库使用记录.md").apply { parentFile.mkdirs(); writeText("# 旧账\n") }
        assertEquals(old, NovelLexiconTool.ledgerFile(dir))
    }

    @Test
    fun `old hub name works without a lexicon folder`() {
        val dir = book()
        File(dir, "项目中枢").mkdirs()
        assertEquals(File(dir, "项目中枢/词库使用记录.md"), NovelLexiconTool.ledgerFile(dir))
    }
}
