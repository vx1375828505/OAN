package com.ai.assistance.quro.plugin

import com.ai.assistance.quro.ui.plugins.PluginSandboxResourceResolver
import com.ai.assistance.quro.ui.plugins.PluginUiMapper
import com.ai.assistance.quro.ui.plugins.PluginUiStrings
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Batch 4 audit regressions: plugin isolation, pending lifecycle, transactions. */
class PluginAuditBatch4Test {

    @get:Rule
    val folder = TemporaryFolder()

    private val host = OaoHostEnvironment(
        oaoVersionName = "1.22",
        oaoVersionCode = 44,
        androidSdkInt = 35,
        supportedAbis = setOf("arm64-v8a"),
    )

    private val strings = PluginUiStrings(
        notInstalledLabel = "Not installed",
        installedLabel = "Installed",
        aiCheckInstallLabel = "AI Check & Install",
        uninstallLabel = "Uninstall",
        dialogTitleAvailable = "Plugin Available",
        dialogTitleUnavailable = "Plugin Unavailable",
        dialogInstallQuestion = "Install this plugin?",
        dialogYes = "Yes",
        dialogNo = "No",
        noSummaryFallback = "No description",
        reasonPrefixFormat = { "Reason: $it" },
    )

    private fun manifest(
        id: String = "demo",
        version: String = "1.0.0",
        entryKind: String = "html",
        entryPath: String = "ui/index.html",
        capabilities: String = "[\"ui.html\"]",
    ): String = """
        {
          "formatVersion": 1,
          "id": "$id",
          "name": "Demo $id",
          "version": "$version",
          "summary": "Demo plugin.",
          "compatibility": {
            "platforms": ["android"],
            "requiredCapabilities": $capabilities
          },
          "entry": {"kind": "$entryKind", "path": "$entryPath", "title": "Demo", "icon": "extension"}
        }
    """.trimIndent()

    private fun pluginZip(
        fileName: String,
        manifestJson: String,
        entries: Map<String, String> = mapOf("ui/index.html" to "<html>ok</html>"),
    ): File {
        val out = File(folder.root, fileName)
        ZipOutputStream(FileOutputStream(out)).use { zos ->
            zos.putNextEntry(ZipEntry("manifest.json"))
            zos.write(manifestJson.toByteArray(Charsets.UTF_8))
            zos.closeEntry()
            for ((path, content) in entries) {
                zos.putNextEntry(ZipEntry(path))
                zos.write(content.toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }
        }
        return out
    }

    @Test
    fun `per-plugin origin is distinct and entry path is encoded`() {
        val a = PluginSandboxResourceResolver.sandboxHostFor("plugin-a")
        val b = PluginSandboxResourceResolver.sandboxHostFor("plugin-b")
        val punct = PluginSandboxResourceResolver.sandboxHostFor("plugin_a")
        assertNotEquals(a, b)
        assertNotEquals(a, punct)
        assertTrue(a.endsWith(".oao-plugin.local"))
        assertTrue(
            PluginSandboxResourceResolver.isAllowedSandboxOrigin(
                "https", a, -1, null, expectedHost = a,
            ),
        )
        assertFalse(
            PluginSandboxResourceResolver.isAllowedSandboxOrigin(
                "https", b, -1, null, expectedHost = a,
            ),
        )
        assertEquals(
            "ui/my%20page%23x%3Fy%25z.html",
            PluginSandboxResourceResolver.encodeEntryPath("ui/my page#x?y%z.html"),
        )
        val csp = PluginSandboxResourceResolver.SANDBOX_CSP
        assertTrue(csp.contains("connect-src 'none'"))
        assertTrue(csp.contains("worker-src 'none'"))
        assertTrue(csp.contains("frame-src 'none'"))
    }

    @Test
    fun `static check requires real entry and honest storage capability`() {
        val missingEntry = PluginManifest.fromJson(
            manifest(entryKind = "headless", entryPath = "worker.js"),
        )
        val issues = PluginCompatibilityChecker.staticIssues(
            missingEntry,
            setOf("manifest.json"),
            host,
        )
        assertTrue(issues.any { it.contains("missing from package") })

        val noEntry = PluginManifest.fromJson(
            """{"formatVersion":1,"id":"x","name":"X","version":"1","summary":"s",
               "compatibility":{"platforms":["android"]}}""",
        )
        assertTrue(
            PluginCompatibilityChecker.staticIssues(noEntry, setOf("manifest.json"), host)
                .any { it.contains("Missing entry") },
        )

        val storage = PluginManifest.fromJson(
            manifest(capabilities = "[\"ui.html\",\"storage.plugin_sandbox\"]"),
        )
        assertTrue(
            PluginCompatibilityChecker.staticIssues(
                storage,
                setOf("manifest.json", "ui/index.html"),
                host,
            ).any { it.contains("storage.plugin_sandbox") },
        )
        assertFalse("storage.plugin_sandbox" in PluginFormat.DEFAULT_HOST_CAPABILITIES)
    }

    @Test
    fun `pending delete removes package and does not resurrect on rescan`() {
        val manager = PluginManager(File(folder.root, "plugins-delete"))
        val pending = manager.importFromFile(pluginZip("a.oaoplugin", manifest()))!!
        assertTrue(manager.deletePending(pending.pendingId))
        assertTrue(manager.state.value.pending.isEmpty())
        assertFalse(pending.packageFile.exists())
        manager.scanPendingDirectory()
        assertTrue(manager.state.value.pending.isEmpty())
        // A fresh manager over the same directory must not resurrect it either.
        val reopened = PluginManager(File(folder.root, "plugins-delete"))
        assertTrue(reopened.state.value.pending.isEmpty())
    }

    @Test
    fun `pending quota bounds item count`() {
        val manager = PluginManager(File(folder.root, "plugins-quota"))
        repeat(PluginManager.MAX_PENDING_ITEMS) { i ->
            val f = File(folder.root, "pkg-$i.oaoplugin").apply {
                writeText("not-a-zip-$i", Charsets.UTF_8)
            }
            assertNotNull(manager.importFromFile(f))
        }
        val extra = File(folder.root, "pkg-extra.oaoplugin").apply {
            writeText("not-a-zip-extra", Charsets.UTF_8)
        }
        assertNull(manager.importFromFile(extra))
        assertEquals(PluginManager.MAX_PENDING_ITEMS, manager.state.value.pending.size)
    }

    @Test
    fun `scan cleans import temp leftovers`() {
        val base = File(folder.root, "plugins-tmp")
        val manager = PluginManager(base)
        val leftover = File(manager.pendingDir, ".import-deadbeef.tmp").apply {
            writeText("partial", Charsets.UTF_8)
        }
        manager.scanPendingDirectory()
        assertFalse(leftover.exists())
    }

    @Test
    fun `pending filename collision keeps both packages`() {
        val base = File(folder.root, "plugins-collision")
        val manager = PluginManager(base)
        val first = manager.importFromFile(
            pluginZip("same.oaoplugin", manifest(id = "one")),
        )!!
        // Pre-create the would-be destination of a different package with the
        // same stem and hash-prefix shape by importing a second distinct one.
        val second = manager.importFromFile(
            pluginZip("same.oaoplugin", manifest(id = "two", version = "2.0.0")),
        )!!
        assertNotEquals(first.packageFile.canonicalPath, second.packageFile.canonicalPath)
        assertEquals(2, manager.state.value.pending.size)
        assertTrue(first.packageFile.isFile)
        assertTrue(second.packageFile.isFile)
    }

    @Test
    fun `uninstall rolls back when registry persist fails`() = runTest {
        var failWrites = false
        val manager = PluginManager(
            baseDir = File(folder.root, "plugins-uninstall-fail"),
            registryWriter = { file, content ->
                if (failWrites) throw java.io.IOException("disk full")
                PluginManager.atomicWriteTextFile(file, content)
            },
        )
        val pending = manager.importFromFile(pluginZip("a.oaoplugin", manifest()))!!
        manager.checkCompatibility(pending.pendingId, host) { _, _ ->
            AiInspectionOutcome.Compatible()
        }
        val installed = manager.confirmInstall(pending.pendingId)
        failWrites = true
        assertFalse(manager.uninstall(installed.pluginId))
        assertTrue(installed.installDir.isDirectory)
        assertEquals(1, manager.state.value.installed.size)
        failWrites = false
        assertTrue(manager.uninstall(installed.pluginId))
        assertFalse(installed.installDir.exists())
        assertTrue(manager.state.value.installed.isEmpty())
    }

    @Test
    fun `corrupt install journal blocks then explicit repair unblocks`() {
        val base = File(folder.root, "plugins-corrupt").apply { mkdirs() }
        File(base, PluginManager.TX_JOURNAL_FILE_NAME).writeText("{broken", Charsets.UTF_8)
        val manager = PluginManager(base)
        assertTrue(manager.state.value.installRecoveryBlocked)
        assertTrue(manager.repairCorruptInstallJournal())
        assertFalse(manager.state.value.installRecoveryBlocked)
        assertTrue(
            base.listFiles().orEmpty().any { it.name.startsWith("install-tx.corrupt-") },
        )
    }

    @Test
    fun `dialog details show identity replacement and downgrade`() = runTest {
        val manager = PluginManager(File(folder.root, "plugins-dialog"))
        val ok = PluginAiInspector { _, _ -> AiInspectionOutcome.Compatible() }
        val v2 = manager.importFromFile(
            pluginZip("v2.oaoplugin", manifest(version = "2.0.0")),
        )!!
        manager.checkCompatibility(v2.pendingId, host, ok)
        manager.confirmInstall(v2.pendingId)

        val v1 = manager.importFromFile(
            pluginZip("v1.oaoplugin", manifest(version = "1.0.0")),
        )!!
        val dialog = manager.checkCompatibility(v1.pendingId, host, ok)
        assertTrue(dialog.isReplacement)
        assertTrue(dialog.isDowngrade)
        val model = PluginUiMapper.toDialogUiModel(dialog, strings)
        val text = model.detailLines.joinToString("\n")
        assertTrue(text.contains("demo"))
        assertTrue(text.contains("2.0.0"))
        assertTrue(text.contains("1.0.0"))
        assertTrue(text.contains("SHA-256"))
        assertTrue(text.contains("replace"))
        assertTrue(text.contains("downgrade"))
    }

    @Test
    fun `version comparison is numeric`() {
        assertTrue(comparePluginVersions("1.10.0", "1.9.9") > 0)
        assertTrue(comparePluginVersions("1.0.0", "1.0") == 0)
        assertTrue(comparePluginVersions("0.9", "1.0") < 0)
    }
}
