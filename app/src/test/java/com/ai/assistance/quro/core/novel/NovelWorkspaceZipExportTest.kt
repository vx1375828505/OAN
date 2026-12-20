package com.ai.assistance.quro.core.novel

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CancellationException
import java.util.zip.ZipFile

class NovelWorkspaceZipExportTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `exportProseZip includes only formal prose files with raw bytes and chinese names`() {
        val project = tmp.newFolder("测试小说")
        val proseDir = File(project, "正文").apply { mkdirs() }
        val ch1 = File(proseDir, "第001章：开端.txt")
        val ch1Raw = "第一行\r\n第二行\r\n".toByteArray(Charsets.UTF_8)
        ch1.writeBytes(ch1Raw)

        val subVol = File(proseDir, "第一卷").apply { mkdirs() }
        val ch2 = File(subVol, "第002章：转折.txt")
        ch2.writeText("正文内容", Charsets.UTF_8)

        // 草稿与设定不应出现在正文 ZIP 中
        File(project, "01_项目中枢").apply { mkdirs() }.let {
            File(it, "大纲.md").writeText("大纲", Charsets.UTF_8)
        }
        File(project, ".draft_branch").apply { mkdirs() }.let {
            File(it, "草稿第一章.txt").writeText("草稿", Charsets.UTF_8)
        }

        val outDir = tmp.newFolder("out_prose")
        val result = NovelWorkspaceZipExport.exportProseZip(project, outDir, "测试小说")

        assertTrue(result.file.exists())
        assertEquals(2, result.fileCount)

        ZipFile(result.file, Charsets.UTF_8).use { zip ->
            val names = zip.entries().toList().map { it.name }.sorted()
            assertEquals(listOf("第001章：开端.txt", "第一卷/第002章：转折.txt"), names)
            val entryBytes = zip.getInputStream(zip.getEntry("第001章：开端.txt")).readBytes()
            assertArrayEquals(ch1Raw, entryBytes)
        }
        // 源目录文件未被改动
        assertArrayEquals(ch1Raw, ch1.readBytes())
    }

    @Test
    fun `exportProseZip supports legacy 03_正文 directory`() {
        val project = tmp.newFolder("老书")
        val proseDir = File(project, "03_正文").apply { mkdirs() }
        File(proseDir, "第1章.txt").writeText("旧目录正文", Charsets.UTF_8)

        val outDir = tmp.newFolder("out_legacy")
        val result = NovelWorkspaceZipExport.exportProseZip(project, outDir, "老书")

        ZipFile(result.file, Charsets.UTF_8).use { zip ->
            assertEquals(listOf("第1章.txt"), zip.entries().toList().map { it.name })
        }
    }

    @Test
    fun `exportProjectZip includes drafts and archives but excludes sibling works`() {
        val mount = tmp.newFolder("workspace")
        val bookA = File(mount, "作品甲").apply { mkdirs() }
        File(bookA, "正文").apply { mkdirs() }.let { File(it, "第1章.txt").writeText("甲正文", Charsets.UTF_8) }
        File(bookA, "02_核心资料库").apply { mkdirs() }.let { File(it, "设定.md").writeText("甲设定", Charsets.UTF_8) }
        File(bookA, "草稿").apply { mkdirs() }.let { File(it, "修订稿.txt").writeText("甲草稿", Charsets.UTF_8) }
        File(bookA, "归档").apply { mkdirs() }.let { File(it, "旧版.txt").writeText("甲归档", Charsets.UTF_8) }

        val bookB = File(mount, "作品乙").apply { mkdirs() }
        File(bookB, "正文").apply { mkdirs() }.let { File(it, "第1章.txt").writeText("乙秘密", Charsets.UTF_8) }

        val outDir = tmp.newFolder("out_project")
        val result = NovelWorkspaceZipExport.exportProjectZip(bookA, outDir, "作品甲")

        ZipFile(result.file, Charsets.UTF_8).use { zip ->
            val names = zip.entries().toList().map { it.name }.sorted()
            assertEquals(
                listOf(
                    "02_核心资料库/设定.md",
                    "归档/旧版.txt",
                    "正文/第1章.txt",
                    "草稿/修订稿.txt",
                ),
                names,
            )
            assertFalse(names.any { it.contains("作品乙") || it.contains("乙秘密") })
        }
    }

    @Test(expected = SecurityException::class)
    fun `export rejects outputDir inside projectDir`() {
        val project = tmp.newFolder("书内")
        File(project, "正文").apply { mkdirs() }.let { File(it, "第1章.txt").writeText("内容", Charsets.UTF_8) }
        val insideOut = File(project, "exports").apply { mkdirs() }
        NovelWorkspaceZipExport.exportProjectZip(project, insideOut, "书内")
    }

    @Test
    fun `cancellation deletes temp file and leaves no zip`() {
        val project = tmp.newFolder("取消测试")
        val prose = File(project, "正文").apply { mkdirs() }
        File(prose, "第1章.txt").writeText("A".repeat(1024), Charsets.UTF_8)
        File(prose, "第2章.txt").writeText("B".repeat(1024), Charsets.UTF_8)
        val outDir = tmp.newFolder("out_cancel")

        var calls = 0
        var cancelled = false
        try {
            NovelWorkspaceZipExport.exportProseZip(
                projectDir = project,
                outputDir = outDir,
                bookTitle = "取消测试",
                isCancelled = {
                    calls++
                    calls >= 3
                },
            )
        } catch (_: CancellationException) {
            cancelled = true
        }
        assertTrue(cancelled)
        assertTrue(outDir.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun `outward symlink is skipped`() {
        val project = tmp.newFolder("链接测试")
        val prose = File(project, "正文").apply { mkdirs() }
        File(prose, "正常章.txt").writeText("正常", Charsets.UTF_8)

        val outside = tmp.newFile("secret.txt").apply { writeText("外部机密", Charsets.UTF_8) }
        val link = File(prose, "越界链接.txt")
        val created = runCatching { Files.createSymbolicLink(link.toPath(), outside.toPath()) }.isSuccess
        if (!created) return

        val outDir = tmp.newFolder("out_link")
        val result = NovelWorkspaceZipExport.exportProseZip(project, outDir, "链接测试")

        ZipFile(result.file, Charsets.UTF_8).use { zip ->
            val names = zip.entries().toList().map { it.name }
            assertEquals(listOf("正常章.txt"), names)
        }
    }
}
