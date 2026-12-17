package com.ai.assistance.quro.core.novel.graph

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** [T-novel-graph-ai] 给 AI 分页读全书、读现有关系图的文字。 */
class RelationGraphTextTest {

    private val chapters = (1..12).map { RelationGraphText.Chapter("第${it}章", "字".repeat(2500 + it * 300)) }

    @Test
    fun `page zero is the cast and every chapter appears in order`() {
        val pages = RelationGraphText.pages("林舟：主角", chapters)
        assertTrue(pages.first().text.contains("林舟"))
        assertEquals(0, pages.first().firstChapter)
        assertTrue(pages.size >= 3)
        pages.drop(1).forEach { assertTrue("page too big: ${it.text.length}", it.text.length <= RelationGraphText.PAGE_BUDGET + 200) }
        assertEquals(chapters.size, pages.last().lastChapter)
        val joined = pages.joinToString("") { it.text }
        var last = -1
        chapters.forEach { c ->
            val i = joined.indexOf(c.title)
            assertTrue("${c.title} missing", i >= 0)
            assertTrue("${c.title} out of order", i > last)
            last = i
        }
    }

    @Test
    fun `a page says where it is and what to read next`() {
        val pages = RelationGraphText.pages("", chapters)
        val second = RelationGraphText.renderPage(pages, 1)
        assertTrue(second.contains("/${pages.size - 1}"))
        val lastPage = RelationGraphText.renderPage(pages, pages.lastIndex)
        assertTrue(lastPage.isNotBlank())
    }

    @Test
    fun `summary lists people and relations`() {
        val people = listOf(GraphPerson(name = "林舟", role = "protagonist", faction = "青云门"))
        val rels = listOf(NovelRelationship(id = "1", workId = "w", fromName = "林舟", toName = "魔尊", type = "杀父之仇", strength = 5, evidence = "第3章"))
        val s = RelationGraphText.summary("测试书", rels, people)
        assertTrue(s.contains("林舟"))
        assertTrue(s.contains("魔尊"))
        assertTrue(s.contains("杀父之仇"))
        assertTrue(RelationGraphText.summary("空书", emptyList(), emptyList()).isNotBlank())
    }
}
