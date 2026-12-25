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

        File(project, "02_核心资料库/全书总纲.md").writeText("用户手动改过的新总纲", Charsets.UTF_8)

        val merged = NovelDraftBranchStore.mergeApproved(project, "task-4")
        assertFalse(merged.ok)
        assertEquals(1, merged.issues.size)
        assertEquals("旧规则内容", File(project, "01_项目中枢/精修规则.md").readText(Charsets.UTF_8))
        assertEquals("用户手动改过的新总纲", File(project, "02_核心资料库/全书总纲.md").readText(Charsets.UTF_8))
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
    fun `selectedPaths merges only approved checked items and ignores pending unchecked or rejected`() {
        val project = createProject()
        NovelDraftBranchStore.stageFile(project, "task-sel", "01_项目中枢/精修规则.md", "新规则内容", "file_write")
        NovelDraftBranchStore.stageFile(project, "task-sel", "02_核心资料库/全书总纲.md", "新总纲内容", "file_write")
        NovelDraftBranchStore.stageFile(project, "task-sel", "正文/第001章：初章.txt", "新第一章", "novel_write")
        NovelDraftBranchStore.setReviewStatus(project, "task-sel", "01_项目中枢/精修规则.md", NovelDraftBranchStore.ReviewStatus.APPROVED)
        NovelDraftBranchStore.setReviewStatus(project, "task-sel", "正文/第001章：初章.txt", NovelDraftBranchStore.ReviewStatus.REJECTED)

        // 总纲仍是待审：即使被勾选，未经批准也不得静默合入。
        val merged = NovelDraftBranchStore.mergeApproved(
            projectDir = project,
            branchId = "task-sel",
            selectedPaths = setOf("01_项目中枢/精修规则.md", "02_核心资料库/全书总纲.md", "正文/第001章：初章.txt"),
        )

        assertTrue(merged.ok)
        assertEquals(listOf("01_项目中枢/精修规则.md"), merged.mergedPaths)
        assertEquals("新规则内容", File(project, "01_项目中枢/精修规则.md").readText(Charsets.UTF_8))
        assertEquals("旧总纲内容", File(project, "02_核心资料库/全书总纲.md").readText(Charsets.UTF_8))
        assertEquals("正式第一章内容", File(project, "正文/第001章：初章.txt").readText(Charsets.UTF_8))
    }

    @Test
    fun `merge rejects draft changed after approval`() {
        val project = createProject()
        NovelDraftBranchStore.stageFile(project, "task-bind", "01_项目中枢/精修规则.md", "作者看过的新规则", "file_write")
        NovelDraftBranchStore.setReviewStatus(project, "task-bind", "01_项目中枢/精修规则.md", NovelDraftBranchStore.ReviewStatus.APPROVED)

        // 批准后草稿被后台改动（绕过暂存直接改文件模拟竞态）。
        val draftFile = File(
            project,
            "${NovelDraftBranchStore.DRAFT_BRANCH_DIR}/branches/task-bind/files/01_项目中枢/精修规则.md",
        )
        draftFile.writeText("没看过的偷换内容", Charsets.UTF_8)

        val merged = NovelDraftBranchStore.mergeApproved(project, "task-bind")
        assertFalse(merged.ok)
        assertEquals("旧规则内容", File(project, "01_项目中枢/精修规则.md").readText(Charsets.UTF_8))
    }

    @Test
    fun `merge rejects when expected revision differs from current draft`() {
        val project = createProject()
        NovelDraftBranchStore.stageFile(project, "task-rev", "01_项目中枢/精修规则.md", "第一版规则", "file_write")
        val entryV1 = NovelDraftBranchStore.getBranch(project, "task-rev")!!.entries.single()
        NovelDraftBranchStore.stageFile(project, "task-rev", "01_项目中枢/精修规则.md", "第二版规则", "file_write")
        NovelDraftBranchStore.setReviewStatus(project, "task-rev", "01_项目中枢/精修规则.md", NovelDraftBranchStore.ReviewStatus.APPROVED)

        val merged = NovelDraftBranchStore.mergeApproved(
            projectDir = project,
            branchId = "task-rev",
            selectedPaths = setOf("01_项目中枢/精修规则.md"),
            expectedSelections = listOf(
                NovelDraftBranchStore.MergeSelection(
                    relativePath = "01_项目中枢/精修规则.md",
                    revision = entryV1.revision,
                    draftSha256 = entryV1.draftSha256,
                ),
            ),
        )
        assertFalse(merged.ok)
        assertEquals("旧规则内容", File(project, "01_项目中枢/精修规则.md").readText(Charsets.UTF_8))
    }

    @Test
    fun `corrupt manifest surfaces error and is never overwritten`() {
        val project = createProject()
        NovelDraftBranchStore.stageFile(project, "task-corrupt", "01_项目中枢/精修规则.md", "新规则内容", "file_write")
        val manifest = File(
            project,
            "${NovelDraftBranchStore.DRAFT_BRANCH_DIR}/branches/task-corrupt/manifest.json",
        )
        manifest.writeText("{损坏的清单", Charsets.UTF_8)

        val branch = NovelDraftBranchStore.getBranch(project, "task-corrupt")
        assertNotNull(branch!!.manifestError)

        val staged = NovelDraftBranchStore.stageFile(project, "task-corrupt", "02_核心资料库/全书总纲.md", "新总纲", "file_write")
        assertFalse(staged.ok)
        assertEquals("{损坏的清单", manifest.readText(Charsets.UTF_8))

        val merged = NovelDraftBranchStore.mergeApproved(project, "task-corrupt")
        assertFalse(merged.ok)
        assertEquals("旧规则内容", File(project, "01_项目中枢/精修规则.md").readText(Charsets.UTF_8))
    }

    @Test
    fun `restaging approved draft resets to pending with bound hash`() {
        val project = createProject()
        NovelDraftBranchStore.stageFile(project, "task-restage", "01_项目中枢/精修规则.md", "第一版", "file_write")
        NovelDraftBranchStore.setReviewStatus(project, "task-restage", "01_项目中枢/精修规则.md", NovelDraftBranchStore.ReviewStatus.APPROVED)
        NovelDraftBranchStore.stageFile(project, "task-restage", "01_项目中枢/精修规则.md", "第二版", "file_write")

        val entry = NovelDraftBranchStore.getBranch(project, "task-restage")!!.entries.single()
        assertEquals(NovelDraftBranchStore.ReviewStatus.PENDING, entry.status)
        assertEquals(NovelDraftBranchStore.sha256Hex("第二版"), entry.draftSha256)
    }

    @Test
    fun `incomplete merge journal recovers formal file and approval state`() {
        val project = createProject()
        NovelDraftBranchStore.stageFile(project, "task-journal", "01_项目中枢/精修规则.md", "合入中的新规则", "file_write")
        NovelDraftBranchStore.setReviewStatus(project, "task-journal", "01_项目中枢/精修规则.md", NovelDraftBranchStore.ReviewStatus.APPROVED)

        // 模拟进程在写回正式文件后、清单更新前被杀：journal=APPLIED，正式文件已是草稿内容。
        val mergeId = "20261225_000000_000_task-journal"
        val mergeDir = File(project, "${NovelDraftBranchStore.DRAFT_BRANCH_DIR}/merged/$mergeId")
        File(mergeDir, "backups/01_项目中枢").mkdirs()
        File(mergeDir, "backups/01_项目中枢/精修规则.md").writeText("旧规则内容", Charsets.UTF_8)
        val baselineSha = NovelDraftBranchStore.sha256Hex("旧规则内容")
        val mergedSha = NovelDraftBranchStore.sha256Hex("合入中的新规则")
        File(mergeDir, "journal.json").writeText(
            """{"mergeId":"$mergeId","branchId":"task-journal","phase":"APPLIED","items":[{"relativePath":"01_项目中枢/精修规则.md","isNew":false,"baselineSha256":"$baselineSha","mergedSha256":"$mergedSha"}]}""",
            Charsets.UTF_8,
        )
        File(project, "01_项目中枢/精修规则.md").writeText("合入中的新规则", Charsets.UTF_8)

        val recoveries = NovelDraftBranchStore.recoverIncompleteMerges(project)
        assertEquals(1, recoveries.size)
        assertTrue(recoveries.single().ok)
        assertEquals("旧规则内容", File(project, "01_项目中枢/精修规则.md").readText(Charsets.UTF_8))
        val entry = NovelDraftBranchStore.getBranch(project, "task-journal")!!.entries.single()
        assertEquals(NovelDraftBranchStore.ReviewStatus.APPROVED, entry.status)
        assertNull(entry.mergeId)
    }

    @Test
    fun `awaitingAuthorCount excludes rejected and merged`() {
        val project = createProject()
        NovelDraftBranchStore.stageFile(project, "task-count", "01_项目中枢/精修规则.md", "新规则", "file_write")
        NovelDraftBranchStore.stageFile(project, "task-count", "02_核心资料库/全书总纲.md", "新总纲", "file_write")
        NovelDraftBranchStore.stageFile(project, "task-count", "正文/第001章：初章.txt", "新第一章", "novel_write")
        NovelDraftBranchStore.setReviewStatus(project, "task-count", "02_核心资料库/全书总纲.md", NovelDraftBranchStore.ReviewStatus.APPROVED)
        NovelDraftBranchStore.setReviewStatus(project, "task-count", "正文/第001章：初章.txt", NovelDraftBranchStore.ReviewStatus.REJECTED)

        val entries = NovelDraftBranchStore.getBranch(project, "task-count")!!.entries
        assertEquals(2, NovelDraftBranchStore.awaitingAuthorCount(entries))
    }
}
