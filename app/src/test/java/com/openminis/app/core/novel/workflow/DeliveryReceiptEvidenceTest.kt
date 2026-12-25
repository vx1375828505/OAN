package com.openminis.app.core.novel.workflow

import com.ai.assistance.quro.core.novel.NovelDraftBranchStore
import com.ai.assistance.quro.core.novel.workflow.DeliveryResult
import com.ai.assistance.quro.core.novel.workflow.DraftBranchChapterSink
import com.ai.assistance.quro.core.novel.workflow.FileChapterSink
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** 交付回执必须区分「已暂存待审」与「已写正式文件」，暂存回执不得冒充已合入。 */
class DeliveryReceiptEvidenceTest {

    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun `draft branch sink receipt carries branch status revision and hash without merge id`() {
        val project = File(folder.root, "作品").apply { File(this, "正文").mkdirs() }
        val sink = DraftBranchChapterSink(projectDir = project, branchId = "wf-1")
        val result = sink.write("work-1", "ch-1", "第一章", "章节正文内容")

        assertEquals(DeliveryResult.KIND_STAGED_DRAFT, result.deliveryKind)
        assertEquals("wf-1", result.branchId)
        assertEquals("正文/ch-1.txt", result.relativePath)
        assertEquals(NovelDraftBranchStore.ReviewStatus.PENDING.name, result.reviewStatus)
        assertNull(result.mergeId)
        assertEquals(1, result.draftRevision)
        assertEquals(NovelDraftBranchStore.sha256Hex("章节正文内容"), result.draftSha256)
        // 正式文件未被写，内容只在草稿区。
        assertFalse(File(project, "正文/ch-1.txt").exists())

        val roundTrip = DeliveryResult.fromJson(result.toJson())
        assertEquals(result, roundTrip)
    }

    @Test
    fun `file sink receipt is formal without draft evidence`() {
        val sink = FileChapterSink(folder.root)
        val result = sink.write("work-1", "ch-1", "第一章", "章节正文内容")
        assertEquals(DeliveryResult.KIND_FORMAL, result.deliveryKind)
        assertNull(result.branchId)
        assertNull(result.reviewStatus)
        assertNull(result.mergeId)
        assertNotNull(result.chapterId)
    }

}
