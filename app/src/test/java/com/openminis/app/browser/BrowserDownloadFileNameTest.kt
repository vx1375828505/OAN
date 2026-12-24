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
 */
@RunWith(RobolectricTestRunner::class)
class BrowserDownloadFileNameTest {

    @get:Rule
    val folder = TemporaryFolder()

    @Test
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

    @Test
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

    @Test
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

    @Test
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

    @Test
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

    @Test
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

    @Test
    fun `both download paths resolve destinations through the validated helper`() {
        val poolSrc = ProductionSources.read("browser/BrowserTabPool.kt")
        // URL download and blob download: one contained resolution each,
        // and the old unvalidated uniqueFile is gone.
        assertEquals(2, poolSrc.split("uniqueDownloadFile(dir, name)").size - 1)
        assertTrue(poolSrc.contains("validatedDownloadFileName(filename)"))
        assertFalse(poolSrc.contains("uniqueFile(dir"))
    }
}
