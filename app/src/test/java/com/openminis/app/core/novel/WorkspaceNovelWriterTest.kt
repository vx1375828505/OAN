package com.ai.assistance.quro.core.novel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * [T-novel-workspace-truth] 写路径的四条硬规矩。
 *
 * 这些测试守的不是"功能能不能跑"，而是**会不会写坏用户的书**：
 * 不覆盖、不越界、删除必留底、序号不回退。每一条都对应一个真实事故场景。
 */
class WorkspaceNovelWriterTest {

    private fun tmp(): File = Files.createTempDirectory("wsrw").toFile().apply { deleteOnExit() }

    /** 造一个最小项目：有正文目录，可放 N 章现成文件。 */
    private fun project(textDirName: String = "正文", vararg chapterFiles: String): File {
        val root = tmp()
        val text = File(root, textDirName).apply { mkdirs() }
        chapterFiles.forEach { File(text, it).writeText("旧内容：$it", Charsets.UTF_8) }
        return root
    }

    @Test
    fun `refuses to write into a folder that is not a novel project`() {
        val notAProject = tmp()
        val r = WorkspaceNovelWriter.createChapter(notAProject, "第一章")
        assertFalse("没有正文目录就不是小说项目，必须拒绝", r.ok)
        assertTrue(r.message.contains("不是小说项目"))
        assertEquals(0, notAProject.listFiles()?.size ?: 0)
    }

    @Test
    fun `first chapter gets number 001 and the legacy naming shape`() {
        val p = project()
        val r = WorkspaceNovelWriter.createChapter(p, "强吻")
        assertTrue(r.message, r.ok)
        assertEquals("第001章：强吻.txt", r.file!!.name)
        assertTrue(r.file!!.parentFile.name == "正文")
    }

    @Test
    fun `number continues from the largest existing one, never restarts`() {
        val p = project(chapterFiles = arrayOf("第011章：甲.txt", "第012章：乙.txt", "第009章：丙.txt"))
        val r = WorkspaceNovelWriter.createChapter(p, "新章")
        assertTrue(r.message, r.ok)
        assertEquals("第013章：新章.txt", r.file!!.name)
    }

    @Test
    fun `existing filename is refused and its content stays untouched`() {
        val p = project(chapterFiles = arrayOf("第001章：撞名.txt"))
        val before = File(p, "正文/第001章：撞名.txt").readText(Charsets.UTF_8)
        val r = WorkspaceNovelWriter.createChapter(p, "撞名", number = 1, content = "我想覆盖你")
        assertFalse("同名必须拒绝，不能悄悄覆盖", r.ok)
        assertTrue(r.message.contains("不覆盖"))
        assertEquals("原内容一个字都不能变", before, File(p, "正文/第001章：撞名.txt").readText(Charsets.UTF_8))
    }

    @Test
    fun `hostile titles are cleaned and cannot escape the text dir`() {
        val p = project()
        val r = WorkspaceNovelWriter.createChapter(p, "../evil/冒:号\n换行")
        assertTrue(r.message, r.ok)
        val f = r.file!!
        // 关键不是名字长什么样，而是它一定落在正文目录里面
        assertEquals(File(p, "正文").canonicalPath, f.parentFile.canonicalPath)
        assertFalse("标题里的斜杠不能变成路径", f.name.contains("/"))
    }

    @Test
    fun `rename keeps the number`() {
        val p = project(chapterFiles = arrayOf("第002章：旧名.txt", "第003章：别的.txt"))
        val r = WorkspaceNovelWriter.renameChapter(File(p, "正文/第002章：旧名.txt"), "新名")
        assertTrue(r.message, r.ok)
        assertEquals("改名后序号必须还是 002", "第002章：新名.txt", r.file!!.name)
        assertFalse("旧文件不该还在", File(p, "正文/第002章：旧名.txt").exists())
    }

    @Test
    fun `rename with the full old title does not double the chapter prefix`() {
        // [T-novel-ui-polish] 改名框默认填「第002章：旧名」，用户只改后半截
        val p = project(chapterFiles = arrayOf("第002章：旧名.txt"))
        val r = WorkspaceNovelWriter.renameChapter(File(p, "正文/第002章：旧名.txt"), "第002章：新名")
        assertTrue(r.message, r.ok)
        assertEquals("第002章：新名.txt", r.file!!.name)
        assertEquals("新名", WorkspaceNovelWriter.stripChapterPrefix("第 2 章 新名"))
        assertEquals("不是序号前缀的不动", "第二部：风起", WorkspaceNovelWriter.stripChapterPrefix("第二部：风起"))
    }

    @Test
    fun `rename refuses a colliding target instead of overwriting`() {
        // 同号撞名才是真场景：两章都是第 002 章，改过去会吃掉其中一章
        val p = project(chapterFiles = arrayOf("第002章：旧名.txt", "第002章：新名.txt"))
        val before = File(p, "正文/第002章：新名.txt").readText(Charsets.UTF_8)
        val clash = WorkspaceNovelWriter.renameChapter(File(p, "正文/第002章：旧名.txt"), "新名")
        assertFalse("撞名要拒绝", clash.ok)
        assertTrue(clash.message.contains("不覆盖"))
        assertTrue("两章都得还在", File(p, "正文/第002章：旧名.txt").isFile)
        assertEquals("目标内容一字不能变", before, File(p, "正文/第002章：新名.txt").readText(Charsets.UTF_8))
    }

    @Test
    fun `delete moves the file to a timestamped backup, never hard-deletes`() {
        val p = project(chapterFiles = arrayOf("第005章：要删的.txt"))
        val victim = File(p, "正文/第005章：要删的.txt")
        val content = victim.readText(Charsets.UTF_8)
        val r = WorkspaceNovelWriter.deleteChapter(victim, p)
        assertTrue(r.message, r.ok)
        assertFalse("正文目录里不该再留着它", victim.exists())
        val backup = r.file!!
        assertNotNull(backup)
        assertTrue("备份必须落在草稿里", backup.absolutePath.contains("草稿"))
        assertTrue("备份要带时间戳，避免多次删除互相覆盖", backup.name.contains("."))
        assertEquals("备份内容必须和原文一致", content, backup.readText(Charsets.UTF_8))
    }

    @Test
    fun `legacy 05_草稿 is preferred when it already exists`() {
        val p = project(textDirName = "03_正文", chapterFiles = arrayOf("第001章：甲.txt"))
        File(p, "05_草稿").mkdirs()
        val r = WorkspaceNovelWriter.deleteChapter(File(p, "03_正文/第001章：甲.txt"), p)
        assertTrue(r.message, r.ok)
        assertTrue("该用用户已有的旧目录，而不是新造一个「草稿」", r.file!!.absolutePath.contains("05_草稿"))
    }

    @Test
    fun `refuses to delete a file outside the project text dir`() {
        val p = project(chapterFiles = arrayOf("第001章：甲.txt"))
        val outside = File(p, "别碰我.txt").apply { writeText("重要", Charsets.UTF_8) }
        val r = WorkspaceNovelWriter.deleteChapter(outside, p)
        assertFalse("不在正文目录里的文件一律不动", r.ok)
        assertTrue("原文件必须还在", outside.isFile)
    }

    @Test
    fun `sanitizer strips path-traversal and separators`() {
        val clean = WorkspaceNovelWriter.sanitizeTitle("a/b\\c:d\ne")
        assertFalse(clean.contains("/"))
        assertFalse(clean.contains("\\"))
        assertFalse(clean.contains(":"))
        assertFalse(clean.contains("\n"))
    }

    @Test
    fun `saveChapter writes into the existing chapter and keeps the file name`() {
        val p = project(chapterFiles = arrayOf("第001章：甲.txt"))
        val f = File(p, "正文/第001章：甲.txt")
        val r = WorkspaceNovelWriter.saveChapter(p, f, "新的正文内容")
        assertTrue(r.message, r.ok)
        assertEquals("新的正文内容", f.readText(Charsets.UTF_8))
        assertEquals("第001章：甲.txt", f.name)
        // tmp 文件不能留在正文目录里冒充一章
        assertEquals(1, File(p, "正文").listFiles()!!.size)
    }

    @Test
    fun `saveChapter refuses files outside the text dir and missing chapters`() {
        val p = project(chapterFiles = arrayOf("第001章：甲.txt"))
        val outside = File(p, "别碰.txt").apply { writeText("原文", Charsets.UTF_8) }
        assertFalse(WorkspaceNovelWriter.saveChapter(p, outside, "覆盖").ok)
        assertEquals("原文", outside.readText(Charsets.UTF_8))
        assertFalse(WorkspaceNovelWriter.saveChapter(p, File(p, "正文/第999章：不存在.txt"), "x").ok)
    }

    @Test
    fun `saveChapter refuses when the folder is not a project`() {
        val notProject = tmp()
        assertFalse(WorkspaceNovelWriter.saveChapter(notProject, File(notProject, "a.txt"), "x").ok)
    }

    // ---- [T-novel-chapter-reorder] 上移 / 下移 = 两章互换序号 ----

    @Test
    fun `swap exchanges the numbers and keeps every word`() {
        val p = project(chapterFiles = arrayOf("第005章：甲.txt", "第006章：乙.txt"))
        val r = WorkspaceNovelWriter.swapChapterNumbers(p, File(p, "正文/第005章：甲.txt"), File(p, "正文/第006章：乙.txt"))
        assertTrue(r.message, r.ok)
        assertEquals("旧内容：第005章：甲.txt", File(p, "正文/第006章：甲.txt").readText(Charsets.UTF_8))
        assertEquals("旧内容：第006章：乙.txt", File(p, "正文/第005章：乙.txt").readText(Charsets.UTF_8))
        val names = File(p, "正文").list()!!.sorted()
        assertEquals("不能多出或留下任何文件（包括临时文件）", listOf("第005章：乙.txt", "第006章：甲.txt"), names)
        val order = WorkspaceNovelLibrary.chaptersOf(File(p, "正文"), "v").map { it.title }
        assertEquals(listOf("第005章：乙", "第006章：甲"), order)
    }

    @Test
    fun `swap works for chapters with the same title and for unpadded author names`() {
        val p = project(chapterFiles = arrayOf("第9章 同名.txt", "第10章 同名.txt"))
        val r = WorkspaceNovelWriter.swapChapterNumbers(p, File(p, "正文/第9章 同名.txt"), File(p, "正文/第10章 同名.txt"))
        assertTrue(r.message, r.ok)
        assertEquals("旧内容：第9章 同名.txt", File(p, "正文/第10章 同名.txt").readText(Charsets.UTF_8))
        assertEquals("旧内容：第10章 同名.txt", File(p, "正文/第9章 同名.txt").readText(Charsets.UTF_8))
        assertEquals("010 补零照原样", "第010章：x.txt", WorkspaceNovelWriter.renumber("第009章：x.txt", 10))
        assertEquals("第9章 x.txt", WorkspaceNovelWriter.renumber("第10章 x.txt", 9))
        assertEquals("第099章：x.txt", WorkspaceNovelWriter.renumber("第100章：x.txt", 99))
    }

    @Test
    fun `swap refuses duplicate numbers, missing numbers and files outside the book`() {
        val p = project(chapterFiles = arrayOf("第002章：甲.txt", "第002章：乙.txt", "楔子.txt"))
        val dup = WorkspaceNovelWriter.swapChapterNumbers(p, File(p, "正文/第002章：甲.txt"), File(p, "正文/第002章：乙.txt"))
        assertFalse(dup.ok)
        val noNumber = WorkspaceNovelWriter.swapChapterNumbers(p, File(p, "正文/楔子.txt"), File(p, "正文/第002章：乙.txt"))
        assertFalse(noNumber.ok)
        val outside = File(p, "第003章：外面.txt").apply { writeText("别动", Charsets.UTF_8) }
        val out = WorkspaceNovelWriter.swapChapterNumbers(p, outside, File(p, "正文/第002章：乙.txt"))
        assertFalse(out.ok)
        assertEquals(listOf("楔子.txt", "第002章：乙.txt", "第002章：甲.txt"), File(p, "正文").list()!!.sorted())
        assertTrue(outside.isFile)
    }

    @Test
    fun `swap refuses when the new name is taken by a third file`() {
        // 第 5、7 章互换时，第 7 章改成「第005章：丙」，若正文里正好有一份同名文件就不能覆盖它
        val p = project(chapterFiles = arrayOf("第005章：甲.txt", "第007章：丙.txt", "第005章：丙.txt"))
        val r = WorkspaceNovelWriter.swapChapterNumbers(p, File(p, "正文/第005章：甲.txt"), File(p, "正文/第007章：丙.txt"))
        assertFalse(r.ok)
        assertTrue(r.message.contains("不覆盖"))
        assertEquals("旧内容：第005章：丙.txt", File(p, "正文/第005章：丙.txt").readText(Charsets.UTF_8))
        assertTrue(File(p, "正文/第005章：甲.txt").isFile)
        assertTrue(File(p, "正文/第007章：丙.txt").isFile)
    }

    @Test
    fun `history versions follow the chapter when it is swapped or renamed`() {
        val p = project(chapterFiles = arrayOf("第001章：甲.txt", "第002章：乙.txt"))
        File(p, "草稿").mkdirs()
        val a = File(p, "正文/第001章：甲.txt")
        val b = File(p, "正文/第002章：乙.txt")
        ChapterVersions.snapshot(p, a, ChapterVersions.REASON_AI)
        ChapterVersions.snapshot(p, b, ChapterVersions.REASON_EDITOR)
        assertTrue(WorkspaceNovelWriter.swapChapterNumbers(p, a, b).ok)
        val movedA = File(p, "正文/第002章：甲.txt")
        val movedB = File(p, "正文/第001章：乙.txt")
        assertEquals(ChapterVersions.REASON_AI, ChapterVersions.list(p, movedA).single().reason)
        assertEquals(ChapterVersions.REASON_EDITOR, ChapterVersions.list(p, movedB).single().reason)

        val renamed = WorkspaceNovelWriter.renameChapter(movedA, "新甲")
        assertTrue(renamed.message, renamed.ok)
        assertEquals("改名后旧版还挂在这一章下", 1, ChapterVersions.list(p, renamed.file!!).size)
        assertEquals(0, ChapterVersions.list(p, movedA).size)
    }

    @Test
    fun `history moves without overwriting when two chapters had the same title`() {
        val p = project(chapterFiles = arrayOf("第001章：同.txt", "第002章：同.txt"))
        File(p, "草稿").mkdirs()
        val a = File(p, "正文/第001章：同.txt")
        val b = File(p, "正文/第002章：同.txt")
        ChapterVersions.snapshot(p, a, ChapterVersions.REASON_AI)
        ChapterVersions.snapshot(p, b, ChapterVersions.REASON_EDITOR)
        assertTrue(WorkspaceNovelWriter.swapChapterNumbers(p, a, b).ok)
        // 原第 1 章（AI改写前那份旧版）现在是第 2 章
        assertEquals(ChapterVersions.REASON_AI, ChapterVersions.list(p, b).single().reason)
        assertEquals(ChapterVersions.REASON_EDITOR, ChapterVersions.list(p, a).single().reason)
        assertEquals("两份旧版都还在", 2, ChapterVersions.versionsDir(p).listFiles()!!.size)
    }
}
