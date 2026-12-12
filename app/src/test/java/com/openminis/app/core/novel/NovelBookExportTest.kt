package com.ai.assistance.quro.core.novel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

/** [T-novel-export-book] 整本书拼成一个 txt：顺序对、卷名只在多卷时写、正文一字不改。 */
class NovelBookExportTest {

    private fun vol(id: String, title: String, order: Int) = NovelVolume(id, "w", title, order, 0L, 0L)
    private fun ch(id: String, vid: String, title: String, order: Int) = NovelChapter(id, vid, title, order, createdAt = 0L, updatedAt = 0L)

    @Test
    fun `single volume book lists chapters in order without a volume heading`() {
        val work = NovelWork(
            "w", "长夜", "", 0L, 0L,
            volumes = listOf(vol("v1", "默认卷", 0)),
            chapters = listOf(ch("c2", "v1", "第002章：乙", 2), ch("c1", "v1", "第001章：甲", 1)),
        )
        val text = NovelBookExport.buildText(work.title, NovelBookExport.sectionsOf(work) { "正文$it\r\n第二行  " })
        assertEquals("长夜\n\n第001章：甲\n\n正文c1\n第二行\n\n\n第002章：乙\n\n正文c2\n第二行\n", text)
    }

    @Test
    fun `multi volume book writes each volume title once before its first chapter`() {
        val work = NovelWork(
            "w", "长夜", "", 0L, 0L,
            volumes = listOf(vol("v2", "下卷", 1), vol("v1", "上卷", 0)),
            chapters = listOf(ch("a", "v1", "一", 0), ch("b", "v1", "二", 1), ch("c", "v2", "三", 0)),
        )
        val sections = NovelBookExport.sectionsOf(work) { "" }
        assertEquals(listOf("上卷", null, "下卷"), sections.map { it.volumeTitle })
        assertEquals(listOf("一", "二", "三"), sections.map { it.chapterTitle })
        val text = NovelBookExport.buildText("长夜", sections)
        assertTrue(text, text.startsWith("长夜\n\n上卷\n\n一\n\n"))
    }

    @Test
    fun `a chapter that cannot be read does not stop the export`() {
        val work = NovelWork(
            "w", "书", "", 0L, 0L,
            volumes = listOf(vol("v1", "卷", 0)),
            chapters = listOf(ch("a", "v1", "一", 0), ch("b", "v1", "二", 1)),
        )
        val sections = NovelBookExport.sectionsOf(work) { if (it == "a") error("坏了") else "好的" }
        assertEquals(listOf("", "好的"), sections.map { it.content })
    }

    @Test
    fun `file name is safe and dated`() {
        val day = Calendar.getInstance().apply { set(2026, Calendar.DECEMBER, 12) }.time
        assertEquals("我的 书-全书-20261212.txt", NovelBookExport.fileName("我的/书", day))
        assertEquals("作品-全书-20261212.txt", NovelBookExport.fileName("  ", day))
    }
}
