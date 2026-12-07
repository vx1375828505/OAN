package com.ai.assistance.quro.core.novel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * 超长章节的读写与字数统计（PROGRESS 遗留清单「超长章节未压测」）。
 *
 * 编辑器是把整章正文读进 Compose state 的，所以章节再长也只有这一份；这里守的是
 * 「仓库层不会因为长度出问题」：写入再读回必须逐字一致，字数统计必须和 countWords 对齐。
 * 刻意不设时间断言——CI 机器快慢差很多，用时间做门槛只会制造假红。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class NovelRepositoryLargeChapterTest {

    @get:Rule
    val folder = TemporaryFolder()

    private fun repo(): NovelRepository = NovelRepository(File(folder.root, "novel"))

    /**
     * 200k 字：CJK 每字计 1、换行不计，贴近真实正文形态。
     * 用码点拼字符串而不是把中文写进源码——kt-selfcheck 要求界面文案进 strings.xml。
     */
    private fun hugeText(): String {
        val paragraph = String(CharArray(60) { i -> (0x4E00 + (i % 300)).toChar() })
        val builder = StringBuilder(210_000)
        while (builder.length < 200_000) {
            builder.append(paragraph).append('\n')
        }
        return builder.toString()
    }

    @Test
    fun `a two hundred thousand character chapter round-trips byte for byte`() {
        val r = repo()
        val work = r.createWork("Long Book", "xianxia", "Volume 1")
        val volumeId = work.volumes.first().id
        val chapter = r.createChapter(work.id, volumeId, "Chapter 1")
        val text = hugeText()

        val written = r.writeChapterContent(work.id, chapter.id, text)
        assertEquals("word count must match countWords for the same text", countWords(text), written.wordCount)
        assertTrue("the fixture must really be long", written.wordCount > 190_000)

        val readBack = r.readChapterContent(work.id, chapter.id)
        assertEquals("content must round-trip unchanged", text, readBack)
    }

    @Test
    fun `rewriting a long chapter keeps the index consistent`() {
        val r = repo()
        val work = r.createWork("Long Book", "xianxia", "Volume 1")
        val chapter = r.createChapter(work.id, work.volumes.first().id, "Chapter 1")

        r.writeChapterContent(work.id, chapter.id, hugeText())
        r.writeChapterContent(work.id, chapter.id, "短了")

        val reloaded = repo().loadWorks().first { it.id == work.id }
        val meta = reloaded.chapters.first { it.id == chapter.id }
        assertEquals("index must follow the shrink", countWords("短了"), meta.wordCount)
        assertEquals("短了", repo().readChapterContent(work.id, chapter.id))
    }
}