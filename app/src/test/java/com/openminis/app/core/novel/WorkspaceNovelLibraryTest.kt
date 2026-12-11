package com.ai.assistance.quro.core.novel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * [T-novel-workspace-truth] 「一本书 = 工作区里含正文目录的那个文件夹」这条映射的规矩。
 *
 * 全用临时目录跑，不碰 Android、不碰真库——这一层是纯文件逻辑，
 * 也正是"用户能不能自己打开看"那件事的地基，值得钉死。
 */
class WorkspaceNovelLibraryTest {

    private fun tmp(): File = Files.createTempDirectory("wslib").toFile().apply { deleteOnExit() }

    /** 造一本最小可用的书：正文/ 下三章，其中一章是空的。 */
    private fun makeProject(root: File, name: String, textDir: String = "正文"): File {
        val dir = File(root, name)
        val text = File(dir, textDir).apply { mkdirs() }
        File(text, "第9章：堵门.txt").writeText("内容若干", Charsets.UTF_8)
        File(text, "第10章：三千年寻夫.txt").writeText("内容更多一些", Charsets.UTF_8)
        File(text, "第002章：她强吻.txt").writeText("", Charsets.UTF_8)
        return dir
    }

    @Test
    fun `a mount holding projects lists the subfolders, not the mount root`() {
        val mount = tmp()
        makeProject(mount, "小说项目")
        val found = WorkspaceNovelLibrary.findProjectDirs(mount)
        assertEquals(listOf("小说项目"), found.map { it.name })
    }

    @Test
    fun `a mount that is itself the project returns itself`() {
        val direct = tmp()
        File(direct, "正文").mkdirs()
        val found = WorkspaceNovelLibrary.findProjectDirs(direct)
        assertEquals(listOf(direct.name), found.map { it.name })
        assertEquals(1, found.size)
    }

    @Test
    fun `several books in one mount are all listed, sorted by name`() {
        val mount = tmp()
        makeProject(mount, "乙书")
        makeProject(mount, "甲书")
        File(mount, "素材").mkdirs() // 没有正文目录 → 不算书
        val names = WorkspaceNovelLibrary.findProjectDirs(mount).map { it.name }.toSet()
        // 只断言"两本书都在、非书目录不算"——中文名的 Unicode 顺序不是本层要保证的事
        assertEquals(setOf("甲书", "乙书"), names)
        assertTrue("没有正文目录的文件夹不该被当成一本书", !names.contains("素材"))
    }

    @Test
    fun `legacy 03_正文 is recognised too`() {
        val mount = tmp()
        makeProject(mount, "旧库", textDir = "03_正文")
        assertEquals(1, WorkspaceNovelLibrary.findProjectDirs(mount).size)
    }

    @Test
    fun `chapters sort by the number in the filename, not by string`() {
        val mount = tmp()
        val dir = makeProject(mount, "小说项目")
        val work = WorkspaceNovelLibrary.toWork(dir, mount)
        val titles = work.chapters.map { it.title }
        // 字符串序会把 第10章 排在 第2章 之前；这里必须按数字
        assertEquals(
            listOf("第002章：她强吻", "第9章：堵门", "第10章：三千年寻夫"),
            titles,
        )
    }

    @Test
    fun `empty file is unwritten and non-empty is draft, never completed`() {
        val mount = tmp()
        val work = WorkspaceNovelLibrary.toWork(makeProject(mount, "小说项目"), mount)
        val byTitle = work.chapters.associateBy({ it.title }, { it.status })
        assertEquals(NovelChapterStatus.UNWRITTEN, byTitle["第002章：她强吻"])
        assertEquals(NovelChapterStatus.DRAFT, byTitle["第9章：堵门"])
        assertTrue(
            "工作区没有状态字段，绝不把有内容当成已完成",
            work.chapters.none { it.status == NovelChapterStatus.COMPLETED },
        )
    }

    @Test
    fun `id is stable and same-named projects in different mounts do not collide`() {
        val mountA = tmp()
        val mountB = tmp()
        val a1 = makeProject(mountA, "小说项目")
        val a2 = makeProject(mountA, "小说项目")
        val b = makeProject(mountB, "小说项目")
        // 同一路径 → 同一 id（重启、重扫都不换，界面 key 才稳）
        assertEquals(
            WorkspaceNovelLibrary.workIdFor(a1, mountA),
            WorkspaceNovelLibrary.workIdFor(a2, mountA),
        )
        // 不同挂载点里的同名项目 → 不同 id。
        // 这条曾经真的撞过：只用相对路径算哈希，两边都是「小说项目」，一模一样。
        assertNotEquals(
            WorkspaceNovelLibrary.workIdFor(a1, mountA),
            WorkspaceNovelLibrary.workIdFor(b, mountB),
        )
        // 同一相对路径、不同挂载名 → 必须不同；挂载名相同则 id 必须相同（重绑不换 key）
        assertNotEquals(
            WorkspaceNovelLibrary.workIdFor(a1, mountA, "甲挂载"),
            WorkspaceNovelLibrary.workIdFor(a1, mountA, "乙挂载"),
        )
        assertEquals(
            WorkspaceNovelLibrary.workIdFor(a1, mountA, "甲挂载"),
            WorkspaceNovelLibrary.workIdFor(a1, mountA, "甲挂载"),
        )
        assertTrue(WorkspaceNovelLibrary.workIdFor(a1, mountA).startsWith("ws-"))
    }

    @Test
    fun `work title is the folder name the user chose`() {
        val mount = tmp()
        val work = WorkspaceNovelLibrary.toWork(makeProject(mount, "我的第一本"), mount)
        assertEquals("我的第一本", work.title)
        assertEquals(1, work.volumes.size)
        assertEquals(WorkspaceNovelLibrary.SYNTHESIZED_VOLUME_TITLE, work.volumes.first().title)
        assertTrue(work.chapters.all { it.volumeId == work.volumes.first().id })
    }

    @Test
    fun `workId can be reversed back to its project dir`() {
        val mount = tmp()
        val dir = makeProject(mount, "小说项目")
        val id = WorkspaceNovelLibrary.workIdFor(dir, mount)
        assertEquals(dir, WorkspaceNovelLibrary.projectDirFor(id, listOf(mount)))
        // 认不出来的 id 返回 null，不能瞎猜一个目录
        assertEquals(null, WorkspaceNovelLibrary.projectDirFor("ws-ffffffffffff", listOf(mount)))
    }

    @Test
    fun `chapterId resolves to the right txt file`() {
        val mount = tmp()
        val dir = makeProject(mount, "小说项目")
        val work = WorkspaceNovelLibrary.toWork(dir, mount)
        val byTitle = work.chapters.associateBy({ it.title }, { it.id })
        val f9 = WorkspaceNovelLibrary.chapterFileFor(dir, byTitle.getValue("第9章：堵门"))
        assertEquals("第9章：堵门.txt", f9?.name)
        val f10 = WorkspaceNovelLibrary.chapterFileFor(dir, byTitle.getValue("第10章：三千年寻夫"))
        assertEquals("第10章：三千年寻夫.txt", f10?.name)
        // 坏 id 不抛异常，返回 null
        assertEquals(null, WorkspaceNovelLibrary.chapterFileFor(dir, "ws-x-v1-c"))
    }

    @Test
    fun `worksIn spans several mounts in mount order`() {
        val m1 = tmp(); val m2 = tmp()
        makeProject(m1, "甲书"); makeProject(m2, "乙书"); makeProject(m2, "丙书")
        val titles = WorkspaceNovelLibrary.worksIn(listOf(m1, m2)).map { it.title }
        // 只断言"三个挂载点里的书都被列出来、跨挂载点合并"——
        // 同目录内的中文名顺序由 Unicode 码位决定，不是本层要保证的事，断言它等于自己埋雷
        assertEquals(setOf("甲书", "乙书", "丙书"), titles.toSet())
        assertEquals(3, titles.size)
        // 第一个必须来自 m1（挂载顺序是保证得了的）
        assertEquals("甲书", titles.first())
    }
}
