package com.ai.assistance.quro.core.novel

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** [T-novel-undo] 改稿能撤回：覆盖前存旧版、能列出、能退回，退回本身也能再撤回。 */
class ChapterVersionsTest {

    private fun book(): Pair<File, File> {
        val root = Files.createTempDirectory("cv").toFile().apply { deleteOnExit() }
        File(root, "正文").mkdirs()
        File(root, "草稿").mkdirs()
        val ch = File(root, "正文/第001章：开端.txt").apply { writeText("第一版") }
        return root to ch
    }

    @Test
    fun `snapshot keeps the old text under drafts`() {
        val (root, ch) = book()
        val saved = ChapterVersions.snapshot(root, ch, ChapterVersions.REASON_AI)
        assertNotNull(saved)
        assertEquals("第一版", saved!!.readText())
        assertTrue(saved.path.contains("草稿${File.separator}改稿前"))
        val v = ChapterVersions.list(root, ch).single()
        assertEquals(ChapterVersions.REASON_AI, v.reason)
        assertEquals(3, v.chars)
    }

    @Test
    fun `identical text is not stored twice and blank chapters are skipped`() {
        val (root, ch) = book()
        ChapterVersions.snapshot(root, ch, ChapterVersions.REASON_AI)
        ChapterVersions.snapshot(root, ch, ChapterVersions.REASON_EDITOR)
        assertEquals(1, ChapterVersions.list(root, ch).size)
        ch.writeText("   ")
        assertNull(ChapterVersions.snapshot(root, ch, ChapterVersions.REASON_AI))
    }

    @Test
    fun `restore brings the old text back and keeps the current one`() {
        val (root, ch) = book()
        val old = ChapterVersions.snapshot(root, ch, ChapterVersions.REASON_AI)!!
        ch.writeText("AI 改坏的版本")
        ChapterVersions.restore(root, ch, old)
        assertEquals("第一版", ch.readText())
        val texts = ChapterVersions.list(root, ch).map { it.file.readText() }
        assertTrue("退回前的内容也存了一份", texts.contains("AI 改坏的版本"))
    }

    @Test
    fun `legacy polish backups count as versions and other chapters do not`() {
        val (root, ch) = book()
        File(root, "草稿/第001章：开端_润色前_20261201_101010.txt").writeText("润色前")
        File(root, "草稿/第001章：开端乙_润色前_20261201_101010.txt").writeText("别的章")
        val all = ChapterVersions.list(root, ch)
        assertEquals(1, all.size)
        assertEquals("润色前", all.single().reason)
    }

    @Test(expected = java.io.IOException::class)
    fun `restore refuses files outside the drafts folder`() {
        val (root, ch) = book()
        val outside = File(root, "设定.md").apply { writeText("不是旧版") }
        ChapterVersions.restore(root, ch, outside)
    }
}
