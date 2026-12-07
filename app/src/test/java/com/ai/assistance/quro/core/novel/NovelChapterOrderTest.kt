package com.ai.assistance.quro.core.novel

import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * [NovelRepository.orderedChapterIds] — 目录页与编辑器「上一篇 / 下一篇」共用的阅读顺序。
 *
 * 排序口径：先按卷 order，再按卷内章 order（同序按创建时间稳定）。两处界面如果各写一套，
 * 就会出现「目录里是第 3 章，编辑器下一篇跳到第 5 章」这种错位，所以这里钉死。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class NovelChapterOrderTest {

    @get:Rule
    val folder = TemporaryFolder()

    private fun repo(): NovelRepository = NovelRepository(File(folder.root, "novel"))

    @Test
    fun `chapters follow volume order then chapter order`() {
        val r = repo()
        val work = r.createWork("Book", "xianxia", "Volume 1")
        val v1 = work.volumes.first().id
        val v2 = r.createVolume(work.id, "Volume 2").id
        val a = r.createChapter(work.id, v1, "A")
        val b = r.createChapter(work.id, v1, "B")
        val c = r.createChapter(work.id, v2, "C")

        val ids = r.orderedChapterIds(work.id)
        assertEquals(listOf(a.id, b.id, c.id), ids)

        // 把卷 2 上移到卷 1 前面，阅读顺序必须跟着变
        r.reorderVolumes(work.id, listOf(v2, v1))
        assertEquals(listOf(c.id, a.id, b.id), r.orderedChapterIds(work.id))
    }

    @Test
    fun `unknown work yields an empty order instead of throwing`() {
        val r = repo()
        assertEquals(emptyList<String>(), r.orderedChapterIds("no-such-work"))
    }
}