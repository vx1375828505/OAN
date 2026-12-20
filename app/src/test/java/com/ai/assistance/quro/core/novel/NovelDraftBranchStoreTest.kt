package com.ai.assistance.quro.core.novel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * [NovelDraftBranchStore] 核心语义回归测试（纯 JVM，不依赖 Android）。
 *
 * 注意：当前提交环境无编译/测试运行器，本测试文件随分支交付供 Dot 审查及后续 CI 运行。
 */
class NovelDraftBranchStoreTest {

    @get:Rule
    val folder = TemporaryFolder()

    private fun createProject(): File {
        val project = File(folder.root, "测试作品")
        File(project, "正文").mkdirs()
        File(project, "01_项目中枢").mkdirs()
        File(project, "02_核心资料库").mkdirs()
        File(project, "正文/第001章：初章.txt").writeText("正式第一章内容", Charsets.UTF_8)
        File(project, "01_项目中枢/精修规则.md").writeText("旧规则内容", Charsets.UTF_8)
        File(project, "02_核心资料库/全书总纲.md").writeText("旧总纲内容", Charsets.UTF_8)
        return project
    }

    @Test
    fun `staging new and modified files never changes formal workspace`() {
        val project = createProject()
        val resMod = NovelDraftBranchStore.stageFile(
            projectDir = project,
            branchId = "task-1",
            relativePath = "正文/第001章：初章.txt",
            newContent = "草稿第一章内容",
            source = "novel_polish",
        )
        val resNew = NovelDraftBranchStore.stageFile(
            projectDir = project,
            branchId = "task-1",
            relativePath = "正文/第002章：新章.txt",
            newContent = "全新章节草稿",
            source = "file_write",
        )

        assertTrue(resMod.ok)
        assertFalse(resMod.isNew)
        assertTrue(resNew.ok)
        assertTrue(resNew.isNew)
        assertEquals("正式第一章内容", File(project, "正文/第001章：初章.txt").readText(Charsets.UTF_8))
        assertFalse(File(project, "正文/第002章：新章.txt").exists())
        assertEquals("草稿第一章内容", NovelDraftBranchStore.readDraftText(project, "task-1", "正文/第001章：初章.txt"))
    }

    @Test
    fun `multiple edits in same branch reuse draft and keep original baseline`() {
        val project = createProject()
        NovelDraftBranchStore.stageFile(project, "task-2", "正文/第001章：初章.txt", "第二版草稿", "file_edit")
        val r2 = NovelDraftBranchStore.stageFile(project, "task-2", "正文/第001章：初章.txt", "第三版最终草稿", "file_edit")

        assertTrue(r2.ok)
        assertEquals(2, r2.revision)
        assertEquals("正式第一章内容", File(project, "正文/第001章：初章.txt").readText(Charsets.UTF_8))

        val diff = NovelDraftBranchStore.diffFor(project, "task-2", "正文/第001章：初章.txt")
        assertNotNull(diff)
        assertEquals("正式第一章内容", diff!!.baselineText)
        assertEquals("第三版最终草稿", diff.draftText)
    }

    @Test
    fun `selective approval merges only approved file and leaves others untouched`() {
        val project = createProject()
        NovelDraftBranchStore.stageFile(project, "task-3", "01_项目中枢/精修规则.md", "新规则内容", "file_write")
        NovelDraftBranchStore.stageFile(project, "task-3", "02_核心资料库/全书总纲.md", "新总纲内容", "file_write")

        assertTrue(
            NovelDraftBranchStore.setReviewStatus(
                project,
                "task-3",
                "01_项目中枢/精修规则.md",
                NovelDraftBranchStore.ReviewStatus.APPROVED,
            ),
        )
        assertTrue(
            NovelDraftBranchStore.setReviewStatus(
                project,
                "task-3",
                "02_核心资料库/全书总纲.md",
                NovelDraftBranchStore.ReviewStatus.REJECTED,
            ),
        )

        val merged = NovelDraftBranchStore.mergeApproved(project, "task-3")
        assertTrue(merged.ok)
        assertEquals(listOf("01_项目中枢/精修规则.md"), merged.mergedPaths)
        assertEquals("新规则内容", File(project, "01_项目中枢/精修规则.md").readText(Charsets.UTF_8))
        assertEquals("旧总纲内容", File(project, "02_核心资料库/全书总纲.md").readText(Charsets.UTF_8))
    }

    @Test
    fun `preflight aborts whole batch on baseline conflict`() {
        val project = createProject()
        NovelDraftBranchStore.stageFile(project, "task-4", "01_项目中枢/精修规则.md", "新规则内容", "file_write")
        NovelDraftBranchStore.stageFile(project, "task-4", "02_核心资料库/全书总纲.md", "新总纲内容", "file_write")
        NovelDraftBranchStore.setReviewStatus(project, "task-4", "01_项目中枢/精修规则.md", NovelDraftBranchStore.ReviewStatus.APPROVED)
        NovelDraftBranchStore.setReviewStatus(project, "task-4", "02_核心资料库/全书总纲.md", NovelDraftBranchStore.ReviewStatus.APPROVED)

        // 模拟外部修改了总纲正式文件
        File(project, "02_核心资料库/全书总纲.md").writeText("用户手动改过的新总纲", Charsets.UTF_8)

        val merged = NovelDraftBranchStore.mergeApproved(project, "task-4")
        assertFalse(merged.ok)
        assertEquals(1, merged.issues.size)
        // 整批中止：连没有冲突的规则文件也不得写入
        assertEquals("旧规则内容", File(project, "01_项目中枢/精修规则.md").readText(Charsets.UTF_8))
        assertEquals("用户手动改过的新总纲", File(project, "02_核心资料库/全书总纲.md").readText(Charsets.UTF_8))
        // 草稿必须保留
        assertEquals("新规则内容", NovelDraftBranchStore.readDraftText(project, "task-4", "01_项目中枢/精修规则.md"))
    }

    @Test
    fun `preflight aborts when new target already exists or draft is blank`() {
        val project = createProject()
        NovelDraftBranchStore.stageFile(project, "task-5", "正文/第003章：冲突章.txt", "拟新增内容", "file_write")
        NovelDraftBranchStore.stageFile(project, "task-5", "01_项目中枢/精修规则.md", "   ", "file_write")
        NovelDraftBranchStore.setReviewStatus(project, "task-5", "正文/第003章：冲突章.txt", NovelDraftBranchStore.ReviewStatus.APPROVED)
        NovelDraftBranchStore.setReviewStatus(project, "task-5", "01_项目中枢/精修规则.md", NovelDraftBranchStore.ReviewStatus.APPROVED)

        File(project, "正文/第003章：冲突章.txt").writeText("外部抢先创建的内容", Charsets.UTF_8)

        val merged = NovelDraftBranchStore.mergeApproved(project, "task-5")
        assertFalse(merged.ok)
        assertEquals(2, merged.issues.size)
        assertEquals("外部抢先创建的内容", File(project, "正文/第003章：冲突章.txt").readText(Charsets.UTF_8))
        assertEquals("旧规则内容", File(project, "01_项目中枢/精修规则.md").readText(Charsets.UTF_8))
    }

    @Test
    fun `rollback restores modified formal file and removes newly created file with backup`() {
        val project = createProject()
        NovelDraftBranchStore.stageFile(project, "task-6", "正文/第001章：初章.txt", "合并后的第一章", "novel_write")
        NovelDraftBranchStore.stageFile(project, "task-6", "正文/第004章：新增.txt", "合并新增的内容", "file_write")
        NovelDraftBranchStore.setReviewStatus(project, "task-6", "正文/第001章：初章.txt", NovelDraftBranchStore.ReviewStatus.APPROVED)
        NovelDraftBranchStore.setReviewStatus(project, "task-6", "正文/第004章：新增.txt", NovelDraftBranchStore.ReviewStatus.APPROVED)

        val merged = NovelDraftBranchStore.mergeApproved(project, "task-6")
        assertTrue(merged.ok)
        assertNotNull(merged.mergeId)
        assertEquals("合并后的第一章", File(project, "正文/第001章：初章.txt").readText(Charsets.UTF_8))
        assertTrue(File(project, "正文/第004章：新增.txt").exists())

        val rollback = NovelDraftBranchStore.rollbackMerge(project, merged.mergeId!!)
        assertTrue(rollback.ok)
        assertEquals("正式第一章内容", File(project, "正文/第001章：初章.txt").readText(Charsets.UTF_8))
        assertFalse(File(project, "正文/第004章：新增.txt").exists())
    }

    @Test
    fun `ensureDraftBranchDir adds only missing folder without touching existing files`() {
        val project = createProject()
        assertFalse(NovelDraftBranchStore.draftBranchRoot(project).exists())

        val dir = NovelDraftBranchStore.ensureDraftBranchDir(project)
        assertTrue(dir.isDirectory)
        assertEquals("正式第一章内容", File(project, "正文/第001章：初章.txt").readText(Charsets.UTF_8))
    }

    @Test
    fun `rejects path traversal and writes targeting draft branch area directly`() {
        val project = createProject()
        val r1 = NovelDraftBranchStore.stageFile(project, "task-7", "../outside.txt", "bad", "file_write")
        val r2 = NovelDraftBranchStore.stageFile(project, "task-7", "${NovelDraftBranchStore.DRAFT_BRANCH_DIR}/bypass.txt", "bad", "file_write")
        assertFalse(r1.ok)
        assertFalse(r2.ok)
        assertNull(NovelDraftBranchStore.readDraftText(project, "task-7", "../outside.txt"))
    }

    @Test
    fun `mergeApprovedWithHooks returns failure and rolls back when record save fails`() {
        val project = createProject()
        NovelDraftBranchStore.stageFile(project, "task-rec-fail", "01_项目中枢/精修规则.md", "新规则内容", "file_write")
        NovelDraftBranchStore.stageFile(project, "task-rec-fail", "正文/第002章：新章.txt", "新章内容", "file_write")
        NovelDraftBranchStore.setReviewStatus(project, "task-rec-fail", "01_项目中枢/精修规则.md", NovelDraftBranchStore.ReviewStatus.APPROVED)
        NovelDraftBranchStore.setReviewStatus(project, "task-rec-fail", "正文/第002章：新章.txt", NovelDraftBranchStore.ReviewStatus.APPROVED)

        val merged = NovelDraftBranchStore.mergeApprovedWithHooks(
            projectDir = project,
            branchId = "task-rec-fail",
            saveRecord = { _, _ -> throw java.io.IOException("磁盘写入合入记录失败") },
        )

        assertFalse(merged.ok)
        assertTrue(merged.message.contains("写入合入记录失败"))
        assertEquals("旧规则内容", File(project, "01_项目中枢/精修规则.md").readText(Charsets.UTF_8))
        assertFalse(File(project, "正文/第002章：新章.txt").exists())
        // 草稿与清单仍保留可重试
        assertEquals("新规则内容", NovelDraftBranchStore.readDraftText(project, "task-rec-fail", "01_项目中枢/精修规则.md"))
        val branch = NovelDraftBranchStore.getBranch(project, "task-rec-fail")
        assertTrue(branch!!.entries.all { it.status == NovelDraftBranchStore.ReviewStatus.APPROVED })
    }

    @Test
    fun `mergeApprovedWithHooks returns failure and rolls back when manifest save fails`() {
        val project = createProject()
        NovelDraftBranchStore.stageFile(project, "task-man-fail", "02_核心资料库/全书总纲.md", "新总纲内容", "file_write")
        NovelDraftBranchStore.setReviewStatus(project, "task-man-fail", "02_核心资料库/全书总纲.md", NovelDraftBranchStore.ReviewStatus.APPROVED)

        val merged = NovelDraftBranchStore.mergeApprovedWithHooks(
            projectDir = project,
            branchId = "task-man-fail",
            saveManifest = { _, _ -> throw java.io.IOException("清单保存失败") },
        )

        assertFalse(merged.ok)
        assertTrue(merged.message.contains("更新草稿清单失败"))
        assertEquals("旧总纲内容", File(project, "02_核心资料库/全书总纲.md").readText(Charsets.UTF_8))
        assertEquals("新总纲内容", NovelDraftBranchStore.readDraftText(project, "task-man-fail", "02_核心资料库/全书总纲.md"))
        val branch = NovelDraftBranchStore.getBranch(project, "task-man-fail")
        assertEquals(NovelDraftBranchStore.ReviewStatus.APPROVED, branch!!.entries.single().status)
    }

    @Test
    fun `selectedPaths merges only checked items and ignores unchecked or rejected`() {
        val project = createProject()
        NovelDraftBranchStore.stageFile(project, "task-sel", "01_项目中枢/精修规则.md", "新规则内容", "file_write")
        NovelDraftBranchStore.stageFile(project, "task-sel", "02_核心资料库/全书总纲.md", "新总纲内容", "file_write")
        NovelDraftBranchStore.stageFile(project, "task-sel", "正文/第001章：初章.txt", "新第一章", "novel_write")
        NovelDraftBranchStore.setReviewStatus(project, "task-sel", "正文/第001章：初章.txt", NovelDraftBranchStore.ReviewStatus.REJECTED)

        val merged = NovelDraftBranchStore.mergeApproved(
            projectDir = project,
            branchId = "task-sel",
            selectedPaths = setOf("01_项目中枢/精修规则.md", "正文/第001章：初章.txt"),
        )

        assertTrue(merged.ok)
        assertEquals(listOf("01_项目中枢/精修规则.md"), merged.mergedPaths)
        assertEquals("新规则内容", File(project, "01_项目中枢/精修规则.md").readText(Charsets.UTF_8))
        assertEquals("旧总纲内容", File(project, "02_核心资料库/全书总纲.md").readText(Charsets.UTF_8))
        assertEquals("正式第一章内容", File(project, "正文/第001章：初章.txt").readText(Charsets.UTF_8))
    }
}
