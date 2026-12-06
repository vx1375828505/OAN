package com.ai.assistance.quro.core.novel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * Row-level write operations of [NovelRepository] (rename / reorder / move /
 * status / delete), the data layer behind the novel workspace screens.
 *
 * Robolectric is only needed for `org.json` and `android.util.Log`; the
 * repository itself is plain file I/O under a temp dir.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class NovelRepositoryOpsTest {

    @get:Rule
    val folder = TemporaryFolder()

    private fun repo(): NovelRepository = NovelRepository(File(folder.root, "novel"))

    /** One work with two volumes; volume 0 holds three chapters. */
    private fun fixture(): Pair<NovelRepository, NovelWork> {
        val r = repo()
        val work = r.createWork("Test Book", "xianxia", "Volume 1")
        val second = r.createVolume(work.id, "Volume 2")
        val firstVolumeId = work.volumes.first().id
        repeat(3) { r.createChapter(work.id, firstVolumeId, "Chapter ${it + 1}") }
        r.createChapter(work.id, second.id, "Side chapter")
        return r to r.loadWorks().first { it.id == work.id }
    }

    private fun reloaded(r: NovelRepository, workId: String): NovelWork =
        r.loadWorks().first { it.id == workId }

    // ---------------- rename ----------------

    @Test
    fun renameChapterKeepsTextAndCounts() {
        val (r, work) = fixture()
        val chapter = work.chaptersOfVolume(work.volumes.first().id).first()
        r.writeChapterContent(work.id, chapter.id, "Body text, first line.")
        val renamed = r.updateChapterTitle(work.id, chapter.id, "New chapter title")
        assertEquals("New chapter title", renamed.title)
        val after = reloaded(r, work.id).chapters.first { it.id == chapter.id }
        assertEquals("New chapter title", after.title)
        assertEquals("Body text, first line.", r.readChapterContent(work.id, chapter.id))
        assertEquals(after.wordCount, r.readChapterContent(work.id, chapter.id).let { countWords(it) })
    }

    @Test
    fun renameVolumeKeepsChapterMembership() {
        val (r, work) = fixture()
        val volume = work.volumes.first()
        r.updateVolumeTitle(work.id, volume.id, "Dawn of the Sect")
        val after = reloaded(r, work.id)
        assertEquals("Dawn of the Sect", after.volumes.first { it.id == volume.id }.title)
        assertEquals(3, after.chaptersOfVolume(volume.id).size)
    }

    @Test(expected = IllegalArgumentException::class)
    fun renameMissingVolumeThrows() {
        val (r, work) = fixture()
        r.updateVolumeTitle(work.id, "no-such-volume", "x")
    }

    // ---------------- reorder chapters ----------------

    @Test
    fun reorderChaptersRewritesOrdersWithoutTouchingUpdatedAt() {
        val (r, work) = fixture()
        val volumeId = work.volumes.first().id
        val before = work.chaptersOfVolume(volumeId)
        assertEquals(listOf("Chapter 1", "Chapter 2", "Chapter 3"), before.map { it.title })
        val moved = listOf(before[1].id, before[0].id, before[2].id)
        assertTrue(r.reorderChapters(work.id, volumeId, moved))
        val after = reloaded(r, work.id).chaptersOfVolume(volumeId)
        assertEquals(listOf("Chapter 2", "Chapter 1", "Chapter 3"), after.map { it.title })
        assertEquals(listOf(0, 1, 2), after.map { it.order })
        // Sorting is not writing: updatedAt must stay put, otherwise the
        // "words written in the last 7 days" statistics get polluted.
        after.forEach { ch ->
            assertEquals(before.first { it.id == ch.id }.updatedAt, ch.updatedAt)
        }
    }

    @Test
    fun reorderChaptersLeavesOtherVolumesAlone() {
        val (r, work) = fixture()
        val first = work.volumes[0].id
        val second = work.volumes[1].id
        val otherBefore = reloaded(r, work.id).chaptersOfVolume(second).map { it.id to it.order }
        val ids = reloaded(r, work.id).chaptersOfVolume(first).map { it.id }.reversed()
        assertTrue(r.reorderChapters(work.id, first, ids))
        assertEquals(otherBefore, reloaded(r, work.id).chaptersOfVolume(second).map { it.id to it.order })
    }

    @Test
    fun reorderChaptersIgnoresForeignAndPartialIdLists() {
        val (r, work) = fixture()
        val first = work.volumes[0].id
        val foreign = work.volumes[1].id
        // ids that are not in this volume are dropped; a single surviving id
        // is not a reorder at all
        assertFalse(r.reorderChapters(work.id, first, listOf(foreign, "missing")))
        assertEquals(
            listOf("Chapter 1", "Chapter 2", "Chapter 3"),
            reloaded(r, work.id).chaptersOfVolume(first).map { it.title },
        )
    }

    // ---------------- reorder volumes ----------------

    @Test
    fun reorderVolumesSwapsOrder() {
        val (r, work) = fixture()
        val ids = work.volumes.sortedWith(compareBy({ it.order }, { it.createdAt })).map { it.id }
        assertTrue(r.reorderVolumes(work.id, ids.reversed()))
        val after = reloaded(r, work.id).volumes.sortedBy { it.order }
        assertEquals(ids.reversed(), after.map { it.id })
        assertEquals(listOf(0, 1), after.map { it.order })
    }

    @Test
    fun reorderVolumesNeedsAtLeastTwoVolumes() {
        val r = repo()
        val work = r.createWork("Single volume", "", "Only volume")
        assertFalse(r.reorderVolumes(work.id, work.volumes.map { it.id }))
        // two entries that collapse to one known id is also not a reorder
        assertFalse(r.reorderVolumes(work.id, listOf("nope", "nope")))
    }

    @Test(expected = IllegalArgumentException::class)
    fun reorderVolumesThrowsOnMissingWork() {
        val (r, work) = fixture()
        r.reorderVolumes(work.id + "x", work.volumes.map { it.id })
    }

    // ---------------- move chapter across volumes ----------------

    @Test
    fun moveChapterToVolumeAppendsAtTheEnd() {
        val (r, work) = fixture()
        val first = work.volumes[0].id
        val second = work.volumes[1].id
        val chapter = reloaded(r, work.id).chaptersOfVolume(first).first()
        val moved = r.moveChapterToVolume(work.id, chapter.id, second)
        assertEquals(second, moved.volumeId)
        val after = reloaded(r, work.id)
        assertEquals(2, after.chaptersOfVolume(first).size)
        assertEquals(
            listOf("Side chapter", "Chapter 1"),
            after.chaptersOfVolume(second).map { it.title },
        )
        assertEquals(1, after.chaptersOfVolume(second).last().order)
    }

    // ---------------- status ----------------

    @Test
    fun setChapterStatusAllowsAnyDirection() {
        val (r, work) = fixture()
        val volumeId = work.volumes.first().id
        val chapter = reloaded(r, work.id).chaptersOfVolume(volumeId).first()
        r.writeChapterContent(work.id, chapter.id, "some text")
        r.setChapterStatus(work.id, chapter.id, NovelChapterStatus.COMPLETED)
        assertEquals(
            NovelChapterStatus.COMPLETED,
            reloaded(r, work.id).chapters.first { it.id == chapter.id }.status,
        )
        // manual correction down a level must stick (no "only up" guard here)
        r.setChapterStatus(work.id, chapter.id, NovelChapterStatus.DRAFT)
        val after = reloaded(r, work.id).chapters.first { it.id == chapter.id }
        assertEquals(NovelChapterStatus.DRAFT, after.status)
        assertNotEquals(0, after.wordCount)
    }

    // ---------------- delete ----------------

    @Test
    fun deleteChapterRemovesMetadataAndTextFile() {
        val (r, work) = fixture()
        val volumeId = work.volumes.first().id
        val victim = reloaded(r, work.id).chaptersOfVolume(volumeId).first()
        r.writeChapterContent(work.id, victim.id, "doomed text")
        val md = File(File(File(folder.root, "novel"), "chapters"), work.id)
            .resolve("${victim.id}.md")
        assertTrue(md.exists())
        assertTrue(r.deleteChapter(work.id, victim.id))
        assertFalse(md.exists())
        assertEquals(2, reloaded(r, work.id).chaptersOfVolume(volumeId).size)
        // deleting twice is a no-op report, not a crash
        assertFalse(r.deleteChapter(work.id, victim.id))
    }

    @Test
    fun deleteVolumeCascadesItsChapters() {
        val (r, work) = fixture()
        val doomed = work.volumes[1].id
        val kept = work.volumes[0].id
        assertTrue(r.deleteVolume(work.id, doomed))
        val after = reloaded(r, work.id)
        assertEquals(listOf(kept), after.volumes.map { it.id })
        assertEquals(3, after.chapters.size)
        assertTrue(after.chapters.all { it.volumeId == kept })
    }

    @Test
    fun deleteWorkRemovesItsChapterDirectory() {
        val r = repo()
        val work = r.createWork("Throwaway", "", "Volume 1")
        val volumeId = r.loadWorks().first { it.id == work.id }.volumes.first().id
        val chapter = r.createChapter(work.id, volumeId, "Only chapter")
        r.writeChapterContent(work.id, chapter.id, "text")
        val dir = File(File(folder.root, "novel").resolve("chapters"), work.id)
        assertTrue(dir.exists())
        assertTrue(r.deleteWork(work.id))
        assertFalse(dir.exists())
        assertNull(r.loadWorks().firstOrNull { it.id == work.id })
        assertFalse(r.deleteWork(work.id))
    }

    // ---------------- index survives the round trip ----------------

    @Test
    fun operationsSurviveANewRepositoryInstance() {
        val (r, work) = fixture()
        val volumeId = work.volumes.first().id
        val ids = r.loadWorks().first { it.id == work.id }.chaptersOfVolume(volumeId).map { it.id }
        r.reorderChapters(work.id, volumeId, ids.reversed())
        val reopened = NovelRepository(File(folder.root, "novel"))
        assertEquals(
            listOf("Chapter 3", "Chapter 2", "Chapter 1"),
            reopened.loadWorks().first { it.id == work.id }.chaptersOfVolume(volumeId).map { it.title },
        )
    }
}
