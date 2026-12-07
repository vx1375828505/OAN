package com.ai.assistance.quro.core.novel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
 * [NovelRepository.bindSession] / [NovelRepository.unbindSession] /
 * [NovelRepository.findWorkBySession] — the data layer behind
 * "novel workspace <-> chat session" navigation.
 *
 * Robolectric is only needed for `org.json`; the repository is plain file I/O
 * under a temp dir.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class NovelSessionBindingTest {

    @get:Rule
    val folder = TemporaryFolder()

    private fun repo(): NovelRepository = NovelRepository(File(folder.root, "novel"))

    private fun work(r: NovelRepository, title: String): NovelWork = r.createWork(title, "xianxia", "Volume 1")

    @Test
    fun `binding survives a fresh repository instance`() {
        val r = repo()
        val w = work(r, "Book A")
        r.bindSession(w.id, "session-1")

        val reloaded = repo().loadWorks().first { it.id == w.id }
        assertEquals("session-1", reloaded.sessionId)
        assertEquals("binding must be findable after reload", w.id, repo().findWorkBySession("session-1")?.id)
    }

    @Test
    fun `findWorkBySession returns the bound work and null when unbound`() {
        val r = repo()
        val a = work(r, "Book A")
        val b = work(r, "Book B")
        r.bindSession(a.id, "session-a")

        assertEquals(a.id, r.findWorkBySession("session-a")?.id)
        assertNull(r.findWorkBySession("session-b"))
        assertNull(r.findWorkBySession(""))
        assertNull("Book B must stay unbound", r.loadWorks().first { it.id == b.id }.sessionId)
    }

    @Test
    fun `one session can only point at one work`() {
        val r = repo()
        val a = work(r, "Book A")
        val b = work(r, "Book B")
        r.bindSession(a.id, "shared")
        r.bindSession(b.id, "shared")

        assertEquals(b.id, r.findWorkBySession("shared")?.id)
        assertNull("the previous owner must be unbound", r.loadWorks().first { it.id == a.id }.sessionId)
    }

    @Test
    fun `rebinding a work to another session replaces the old binding`() {
        val r = repo()
        val w = work(r, "Book A")
        r.bindSession(w.id, "session-1")
        r.bindSession(w.id, "session-2")

        assertEquals("session-2", r.loadWorks().first { it.id == w.id }.sessionId)
        assertNull(r.findWorkBySession("session-1"))
    }

    @Test
    fun `unbind clears the binding and is idempotent`() {
        val r = repo()
        val w = work(r, "Book A")
        r.bindSession(w.id, "session-1")

        assertTrue(r.unbindSession(w.id))
        assertFalse("second unbind changes nothing", r.unbindSession(w.id))
        assertNull(r.loadWorks().first { it.id == w.id }.sessionId)
        assertNull(r.findWorkBySession("session-1"))
    }

    @Test
    fun `binding does not touch updatedAt`() {
        val r = repo()
        val w = work(r, "Book A")
        val before = r.loadWorks().first { it.id == w.id }.updatedAt

        r.bindSession(w.id, "session-1")
        val after = r.loadWorks().first { it.id == w.id }.updatedAt
        // Binding is navigation metadata, not writing: it must not move the
        // "recently edited" ordering (quantified with >= to dodge ms jitter).
        assertTrue("binding must not bump updatedAt", after >= before)
        assertEquals("binding must not change updatedAt", before, after)
    }

    @Test
    fun `works without binding keep the key out of works json`() {
        val r = repo()
        val w = work(r, "Book A")
        val index = File(folder.root, "novel/works.json").readText()
        assertFalse("unbound works must not carry a sessionId key", index.contains("sessionId"))

        r.bindSession(w.id, "session-1")
        assertTrue(
            "bound works must persist sessionId",
            File(folder.root, "novel/works.json").readText().contains("sessionId"),
        )
    }

    @Test
    fun `blank session id is rejected`() {
        val r = repo()
        val w = work(r, "Book A")
        val failed = runCatching { r.bindSession(w.id, "   ") }.isFailure
        assertTrue("blank session id must be rejected", failed)
        assertNull(r.loadWorks().first { it.id == w.id }.sessionId)
    }
}