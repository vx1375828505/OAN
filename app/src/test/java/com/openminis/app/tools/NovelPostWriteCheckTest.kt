package com.ai.assistance.quro.tools

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** [T-novel-post-write-check] 写完自动检查：字数变化、AI 味、章尾钩子、禁词。 */
class NovelPostWriteCheckTest {

    private fun book(): File = Files.createTempDirectory("pwc").toFile().apply {
        deleteOnExit()
        File(this, "01_项目中枢").mkdirs()
    }

    @Test
    fun `report shows word change hook and banned words`() {
        val b = book()
        File(b, "01_项目中枢/禁词表.txt").writeText("# 本书禁词\n赫然、竟然\n- 不禁\n")
        val after = "他赫然发现门开着。嘴角勾起一抹笑。\n\n下一刻，门外传来脚步声。"
        val r = NovelPostWriteCheck.report(b, "第001章：开端", "旧的", after)
        assertTrue(r.contains("【写后自检】第001章：开端"))
        assertTrue(r.contains("上一版"))
        assertTrue(r.contains("赫然×1"))
        assertTrue(r.contains("章尾钩子：有"))
        assertTrue(r.contains("套话"))
    }

    @Test
    fun `missing banned list is skipped and parsed list drops comments`() {
        val b = book()
        assertNull(NovelPostWriteCheck.bannedWords(b))
        assertTrue(NovelPostWriteCheck.report(b, "第002章", null, "平平无奇的一段话。").contains("跳过"))
        File(b, "01_项目中枢/禁词表.txt").writeText("> 说明\n甲，乙 丙\n")
        assertEquals(listOf("甲", "乙", "丙"), NovelPostWriteCheck.bannedWords(b))
    }
}
