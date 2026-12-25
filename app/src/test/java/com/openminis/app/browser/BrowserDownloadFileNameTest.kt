package com.ai.assistance.quro.browser

import com.ai.assistance.quro.ProductionSources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.io.File
import java.nio.file.Files

/**
 * [P0-2] Browser download file names are page-controlled (the blob bridge
 * takes the name from page JS; the URL path derives it from
 * Content-Disposition), so a name like `../../evil.txt` must never become a
 * path outside the session workspace. These pin the unified validation and
 * canonical containment both download paths share, and that legitimate
 * names — including `.oaoplugin` packages, which must still reach
 * finishDownload's pending-only routing — pass through unchanged.
 *
 * Call-chain boundaries (Dot review): the two pool entry points are
 * exercised directly below — `saveBlobDownload` (blob:/data: bytes from
 * the JS bridge) and `startUrlDownload` (http/https, name guessed from
 * Content-Disposition) — plus the [BlobDownloadNonceGate] seam the bridge
 * delegates to. What unit tests cannot reach is the WebView itself:
 * JavascriptInterface dispatch, the injected FileReader round-trip, and
 * the download-listener branching in BrowserUseManager need a live
 * WebView, so those links are pinned by source assertions instead
 * (`blob bridge and listener wiring` test). Residuals: one armed nonce
 * slot per tab (a second blob download overwrites the first, which then
 * fails closed), and the nonce proves a download armed the bridge, not
 * that payload/name match that blob — name validation at the pool entry
 * is the containment boundary for the still page-controlled name.
 */
@RunWith(RobolectricTestRunner::class)
class BrowserDownloadFileNameTest {

    @get:Rule
    val folder = TemporaryFolder()

    @Test(timeout = 120_000)
    fun `traversal and path-like download names are rejected`() {
        val rejected = listOf(
            "../../evil.txt",
            "..\\evil.txt",
            "/abs/path.txt",
            "sub/dir.txt",
            "sub\\dir.txt",
            "../chart.oaoplugin",
            "/tmp/chart.oaoplugin",
            "C:\\evil.txt",
            "C:evil.txt",
            "..",
            ".",
            "...",
            "",
            "   ",
            "evil\u0000.txt",
            "evil\n.txt",
            "evil\t.txt",
            "\u007F.txt",
            " report.pdf",
            "report.pdf ",
            "report.",
            "CON.txt",
            "nul",
            "com1.oaoplugin",
        )
        for (name in rejected) {
            assertNull(
                "expected rejection for ${name.replace("\n", "\\n")}",
                BrowserTabPool.validatedDownloadFileName(name),
            )
        }
    }

    @Test(timeout = 120_000)
    fun `legitimate download names pass validation unchanged`() {
        val accepted = listOf(
            "report.pdf",
            "chart.oaoplugin",
            "季度 报告 2026.pdf",
            "图表.oaoplugin",
            "archive.tar.gz",
            "my file (final) v2.docx",
            "downloadfile.bin",
            "noextension",
            ".hidden",
            "console.txt",
            "com10.txt",
        )
        for (name in accepted) {
            assertEquals(name, BrowserTabPool.validatedDownloadFileName(name))
        }
    }

    @Test(timeout = 120_000)
    fun `resolveDownloadDest contains the destination inside the download dir`() {
        val dir = folder.newFolder("workspace")

        val dest = BrowserTabPool.resolveDownloadDest(dir, "季度 报告.pdf")
        assertEquals("季度 报告.pdf", dest?.name)
        assertEquals(dir.canonicalFile, dest?.parentFile)

        val plugin = BrowserTabPool.resolveDownloadDest(dir, "chart.oaoplugin")
        assertEquals(dir.canonicalFile, plugin?.parentFile)

        assertNull(BrowserTabPool.resolveDownloadDest(dir, "../evil.txt"))
        assertNull(BrowserTabPool.resolveDownloadDest(dir, "../../evil.txt"))
        assertNull(BrowserTabPool.resolveDownloadDest(dir, "sub/evil.txt"))
        assertNull(BrowserTabPool.resolveDownloadDest(dir, "/abs/evil.txt"))
        assertNull(BrowserTabPool.resolveDownloadDest(dir, ".."))
        assertNull(BrowserTabPool.resolveDownloadDest(dir, ""))
    }

    @Test(timeout = 120_000)
    fun `resolveDownloadDest refuses a symlink inside the dir that points outside`() {
        val dir = folder.newFolder("workspace")
        val outside = File(folder.root, "outside.txt").apply { writeText("outside") }
        val link = File(dir, "link.txt")
        runCatching {
            Files.createSymbolicLink(link.toPath(), outside.toPath())
        }.getOrElse { return }

        assertNull(BrowserTabPool.resolveDownloadDest(dir, "link.txt"))
        assertNull(BrowserTabPool.uniqueDownloadFile(dir, "link.txt"))
    }

    @Test(timeout = 120_000)
    fun `uniqueDownloadFile variants stay inside the download dir`() {
        val dir = folder.newFolder("workspace")
        File(dir, "report.pdf").writeText("one")
        File(dir, "report-1.pdf").writeText("two")
        File(dir, "chart.oaoplugin").writeText("plugin")

        val dest = BrowserTabPool.uniqueDownloadFile(dir, "report.pdf")
        assertEquals("report-2.pdf", dest?.name)
        assertEquals(dir.canonicalFile, dest?.parentFile)

        val plugin = BrowserTabPool.uniqueDownloadFile(dir, "chart.oaoplugin")
        assertEquals("chart-1.oaoplugin", plugin?.name)
        assertEquals(dir.canonicalFile, plugin?.parentFile)

        // A traversal name is refused outright and creates nothing outside.
        assertNull(BrowserTabPool.uniqueDownloadFile(dir, "../evil.txt"))
        assertFalse(File(folder.root, "evil.txt").exists())
    }

    @Test(timeout = 120_000)
    fun `normalizeDownloadedFileName output still goes through validation`() {
        // Normalization preserves the plugin suffix; the result is a plain
        // basename and passes validation, so pending routing still works.
        val pluginName = BrowserTabPool.normalizeDownloadedFileName(
            guessedName = "chart.oaoplugin.bin",
            url = "https://example.com/download?id=1",
            contentDisposition = null,
        )
        assertEquals("chart.oaoplugin", pluginName)
        assertEquals(pluginName, BrowserTabPool.validatedDownloadFileName(pluginName))

        // A guessed name carrying separators survives normalization
        // untouched, so validation downstream is what refuses it.
        val traversalName = BrowserTabPool.normalizeDownloadedFileName(
            guessedName = "../../evil.txt",
            url = "https://example.com/download",
            contentDisposition = null,
        )
        assertEquals("../../evil.txt", traversalName)
        assertNull(BrowserTabPool.validatedDownloadFileName(traversalName))
        assertTrue(
            BrowserTabPool.resolveDownloadDest(folder.newFolder("ws"), traversalName) == null,
        )
    }

    @Test(timeout = 120_000)
    fun `both download paths resolve destinations through the validated helper`() {
        val poolSrc = ProductionSources.read("browser/BrowserTabPool.kt")
        // URL download and blob download: one contained resolution each,
        // and the old unvalidated uniqueFile is gone.
        assertEquals(2, poolSrc.split("uniqueDownloadFile(dir, name)").size - 1)
        assertTrue(poolSrc.contains("validatedDownloadFileName(filename)"))
        assertFalse(poolSrc.contains("uniqueFile(dir"))
    }

    // -- Entry points: the actual pool functions both download paths call --

    private class PoolFixture(val pool: BrowserTabPool, val workspace: File) {
        val events = java.util.concurrent.CopyOnWriteArrayList<String>()
        val pluginFiles = java.util.concurrent.CopyOnWriteArrayList<File>()
    }

    private fun newPoolFixture(): PoolFixture {
        val app = RuntimeEnvironment.getApplication()
        val sid = "dl-test-" + java.util.UUID.randomUUID()
        val pool = BrowserTabPool(app)
        val fixture = PoolFixture(
            pool,
            File(File(File(app.filesDir, "minis-sessions"), sid), "workspace"),
        )
        pool.onDownloadEvent = { fixture.events.add(it) }
        pool.onPluginPackageDownloaded = { fixture.pluginFiles.add(it) }
        pool.setSession(sid)
        return fixture
    }

    private fun awaitTrue(what: String, timeoutMs: Long = 5_000, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return
            Thread.sleep(20)
        }
        assertTrue("timed out waiting for $what", condition())
    }

    @Test(timeout = 120_000)
    fun `blob entry rejects traversal name and writes nothing`() {
        val f = newPoolFixture()
        f.pool.saveBlobDownload("evil".toByteArray(), "../../evil.txt", "text/plain")
        f.pool.saveBlobDownload("evil".toByteArray(), "..\\evil.txt", "text/plain")
        f.pool.saveBlobDownload("evil".toByteArray(), "", "application/pdf")

        assertEquals(
            listOf(
                "Download failed: invalid file name",
                "Download failed: invalid file name",
                "Download failed: invalid file name",
            ),
            f.events.toList(),
        )
        assertTrue(f.pool.downloads.value.isEmpty())
        // Nothing inside the workspace, and nothing at the traversal target
        // (workspace/../../evil.txt == minis-sessions/evil.txt).
        assertTrue(f.workspace.listFiles().isNullOrEmpty())
        assertFalse(File(f.workspace.parentFile?.parentFile, "evil.txt").exists())
    }

    @Test(timeout = 120_000)
    fun `blob entry rejects symlink escape and leaves target untouched`() {
        val f = newPoolFixture()
        f.workspace.mkdirs()
        val outside = File(folder.root, "outside.txt").apply { writeText("outside") }
        runCatching {
            Files.createSymbolicLink(File(f.workspace, "link.txt").toPath(), outside.toPath())
        }.getOrElse { return }

        f.pool.saveBlobDownload("pwned".toByteArray(), "link.txt", "text/plain")

        assertEquals(listOf("Download failed: invalid file name"), f.events.toList())
        assertTrue(f.pool.downloads.value.isEmpty())
        assertEquals("outside", outside.readText())
    }

    @Test(timeout = 120_000)
    fun `blob entry accepts legit basename and plugin package stays contained`() {
        val f = newPoolFixture()
        f.pool.saveBlobDownload("hello".toByteArray(), "季度 报告.txt", "text/plain")
        f.pool.saveBlobDownload("pkg".toByteArray(), "chart.oaoplugin", null)

        val report = File(f.workspace, "季度 报告.txt")
        awaitTrue("blob file written") { report.exists() && report.readText() == "hello" }
        assertEquals(f.workspace.canonicalFile, report.canonicalFile.parentFile)

        // The .oaoplugin still reaches finishDownload's pending-only routing,
        // with a destination contained in the workspace.
        awaitTrue("plugin routed") { f.pluginFiles.size == 1 }
        assertEquals("chart.oaoplugin", f.pluginFiles[0].name)
        assertEquals(f.workspace.canonicalFile, f.pluginFiles[0].canonicalFile.parentFile)
        assertEquals("pkg", f.pluginFiles[0].readText())
    }

    @Test(timeout = 120_000)
    fun `url entry rejects traversal name from content disposition before any fetch`() {
        val f = newPoolFixture()
        // URLUtil.guessFileName strips a leading directory for '/' but not
        // for '\\', so a backslash traversal reaches validation intact and
        // must be refused synchronously, before registerDownload/network.
        f.pool.startUrlDownload(
            url = "https://example.com/download",
            userAgent = null,
            contentDisposition = "attachment; filename=\"..\\..\\evil.txt\"",
            mimeType = "text/plain",
            contentLength = -1,
        )

        assertEquals(listOf("Download failed: invalid file name"), f.events.toList())
        assertTrue(f.pool.downloads.value.isEmpty())
        assertTrue(f.workspace.listFiles().isNullOrEmpty())
    }

    @Test(timeout = 120_000)
    fun `url entry rejects symlink escape before any fetch`() {
        val f = newPoolFixture()
        f.workspace.mkdirs()
        val outside = File(folder.root, "outside.pdf").apply { writeText("outside") }
        runCatching {
            Files.createSymbolicLink(File(f.workspace, "report.pdf").toPath(), outside.toPath())
        }.getOrElse { return }

        f.pool.startUrlDownload(
            url = "https://example.com/report.pdf",
            userAgent = null,
            contentDisposition = "attachment; filename=\"report.pdf\"",
            mimeType = "application/pdf",
            contentLength = -1,
        )

        assertEquals(listOf("Download failed: invalid file name"), f.events.toList())
        assertTrue(f.pool.downloads.value.isEmpty())
        assertEquals("outside", outside.readText())
    }

    @Test(timeout = 120_000)
    fun `url entry accepts legit basename with contained destination`() {
        val f = newPoolFixture()
        // Port 1 on loopback refuses immediately; acceptance is observable
        // synchronously (event + registered entry) before the fetch settles,
        // so this pins the entry boundary without depending on the network.
        f.pool.startUrlDownload(
            url = "http://127.0.0.1:1/report.pdf",
            userAgent = null,
            contentDisposition = "attachment; filename=\"report.pdf\"",
            mimeType = "application/pdf",
            contentLength = -1,
        )

        assertTrue(f.events.any { it.startsWith("Downloading report.pdf") })
        val entry = f.pool.downloads.value.single()
        assertEquals("report.pdf", entry.filename)
        assertEquals(f.workspace.canonicalFile, entry.destination?.canonicalFile?.parentFile)
        f.pool.cancelDownload(entry.id)
    }

    // -- Nonce gate: the seam the JS bridge entry delegates to --

    @Test(timeout = 120_000)
    fun `nonce gate rejects unarmed mismatched expired and replayed calls`() {
        val gate = BlobDownloadNonceGate()
        // Unarmed: a page calling the bridge on its own.
        assertFalse(gate.consume(null, nowMs = 1_000))
        assertFalse(gate.consume("guessed", nowMs = 1_000))

        // Mismatch burns the armed nonce: the legitimate call after it
        // fails closed too.
        val armed = gate.arm(nowMs = 1_000)
        assertFalse(gate.consume("wrong", nowMs = 1_000))
        assertFalse(gate.consume(armed, nowMs = 1_000))

        // Null nonce likewise burns it.
        val armed2 = gate.arm(nowMs = 1_000)
        assertFalse(gate.consume(null, nowMs = 1_000))
        assertFalse(gate.consume(armed2, nowMs = 1_000))

        // Expired (past the TTL window).
        val armed3 = gate.arm(nowMs = 1_000)
        assertFalse(gate.consume(armed3, nowMs = 1_000 + BlobDownloadNonceGate.TTL_MS + 1))

        // Accepted once at the expiry boundary, then replay is rejected.
        val armed4 = gate.arm(nowMs = 1_000)
        assertTrue(gate.consume(armed4, nowMs = 1_000 + BlobDownloadNonceGate.TTL_MS))
        assertFalse(gate.consume(armed4, nowMs = 1_000))

        // Re-arming replaces the pending nonce (single slot per tab).
        val first = gate.arm(nowMs = 1_000)
        val second = gate.arm(nowMs = 1_000)
        assertTrue(gate.consume(second, nowMs = 1_000))
        val third = gate.arm(nowMs = 1_000)
        assertFalse(gate.consume(first, nowMs = 1_000))
        assertFalse(gate.consume(third, nowMs = 1_000))
    }

    @Test(timeout = 120_000)
    fun `blob bridge and listener wiring goes through the nonce gate`() {
        val managerSrc = ProductionSources.read("browser/BrowserUseManager.kt")
        // The JavascriptInterface entry consumes the gate before decoding;
        // only the download listener's blob: branch arms it, and the
        // injected FileReader script is what carries the nonce back.
        assertTrue(managerSrc.contains("fun saveBlobDownload(dataUrl: String, filename: String, nonce: String?)"))
        assertTrue(managerSrc.contains("blobDownloadNonceGate.consume(nonce)"))
        assertEquals(1, managerSrc.split("blobDownloadNonceGate.arm()").size - 1)
        assertTrue(managerSrc.contains("saveBlobDownload(reader.result"))
        // saveBlobDownloadNative is reachable only from the gated bridge
        // and the listener's native data: branch — definition + 2 calls.
        assertEquals(3, managerSrc.split("saveBlobDownloadNative(").size - 1)
    }
}
