package com.ai.assistance.quro.core.novel.workflow

import com.ai.assistance.quro.core.novel.NovelDraftBranchStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ChapterWorkflowRuntimeRoutingTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `defaultRoutingSink writes bound workspace work into draft branch area`() {
        val appFiles = tmp.newFolder("app_files")
        val project = tmp.newFolder("绑定作品")
        File(project, "正文").mkdirs()
        val formal = File(project, "正文/ch1.txt").apply { writeText("旧正式内容", Charsets.UTF_8) }

        val sink = ChapterWorkflowRuntime.defaultRoutingSink(
            fallbackRoot = appFiles,
            projectResolver = { workId -> if (workId == "ws-1") project else null },
            branchResolver = { "branch-$it" },
        )

        val result = sink.write("ws-1", "ch1", "第一章", "自动写章新内容")
        assertEquals("ch1", result.chapterId)
        assertFalse(result.createdChapter)
        // 正式文件未被直接覆盖
        assertEquals("旧正式内容", formal.readText(Charsets.UTF_8))
        // 草稿已进入草稿分支区
        assertEquals(
            "自动写章新内容",
            NovelDraftBranchStore.readDraftText(project, "branch-ws-1", "正文/ch1.txt"),
        )
    }

    @Test
    fun `defaultRoutingSink keeps FileChapterSink behavior for non-workspace work`() {
        val appFiles = tmp.newFolder("app_files_non_ws")
        val sink = ChapterWorkflowRuntime.defaultRoutingSink(
            fallbackRoot = appFiles,
            projectResolver = { null },
        )

        val result = sink.write("local-1", "ch2", "第二章", "私有目录正文")
        assertTrue(result.createdChapter)
        val landed = File(appFiles, "novel/chapters/local-1/ch2.md")
        assertTrue(landed.exists())
        assertEquals("私有目录正文", landed.readText(Charsets.UTF_8))
    }
}
