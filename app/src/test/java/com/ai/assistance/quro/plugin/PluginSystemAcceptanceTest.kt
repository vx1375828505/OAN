package com.ai.assistance.quro.plugin

import com.ai.assistance.quro.browser.BrowserTabPool
import com.ai.assistance.quro.ui.plugins.PluginUiMapper
import com.ai.assistance.quro.ui.plugins.PluginUiStrings
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * [T-oao-plugin-system] Full acceptance regression tests for Task 04:
 * - Empty initial state
 * - Dual intake paths (local picker + built-in browser download) land in pending only
 * - Read-only metadata inspection (no extraction/execution during check, Zip-Slip rejected)
 * - Non-novel plugin allowed when compatible with OAO host
 * - Dialog rules for "Available" (Yes/No + top-left close) and "Unavailable" (reason, no Yes/No)
 * - Uncertain AI response fails closed
 * - More-tools icon ordering strictly follows install sequence (no pending/headless/sort)
 * - Uninstall invokes stop hook, removes icon, keeps relative order, preserves user novels/exports
 */
class PluginSystemAcceptanceTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val defaultHost = OaoHostEnvironment(
        oaoVersionName = "1.21",
        oaoVersionCode = 43,
        androidSdkInt = 35,
        supportedAbis = setOf("arm64-v8a"),
        supportedCapabilities = PluginFormat.DEFAULT_HOST_CAPABILITIES,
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

    private fun createPluginZip(
        fileName: String,
        manifestJson: String?,
        extraEntries: Map<String, String> = emptyMap(),
    ): File {
        val out = File(folder.root, fileName)
        ZipOutputStream(FileOutputStream(out)).use { zos ->
            if (manifestJson != null) {
                zos.putNextEntry(ZipEntry("manifest.json"))
                zos.write(manifestJson.toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }
            for ((path, content) in extraEntries) {
                zos.putNextEntry(ZipEntry(path))
                zos.write(content.toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }
        }
        return out
    }

    private fun compatibleGraphicsManifest(
        id: String = "graph-demo",
        name: String = "Vector Graph Viewer",
        version: String = "1.0.0",
        summary: String = "Interactive SVG graphics viewer (non-novel utility).",
        entryKind: String = "html",
        entryPath: String = "ui/index.html",
        platforms: String = "[\"android\"]",
        minOaoBuild: Int = 40,
        capabilities: String = "[\"ui.html\",\"ui.svg\"]",
    ): String = """
        {
          "formatVersion": 1,
          "id": "$id",
          "name": "$name",
          "version": "$version",
          "summary": "$summary",
          "compatibility": {
            "platforms": $platforms,
            "minOaoVersionCode": $minOaoBuild,
            "minAndroidSdk": 26,
            "abis": [],
            "requiredCapabilities": $capabilities
          },
          "entry": {
            "kind": "$entryKind",
            "path": "$entryPath",
            "title": "$name",
            "icon": "graphics"
          }
        }
    """.trimIndent()

    @Test
    fun `initial state is empty across pending, installed, and more tools`() {
        val manager = PluginManager(File(folder.root, "plugins-empty"))
        val ui = PluginUiMapper.toScreenUiModel(manager.state.value, strings)
        assertTrue(ui.isEmpty)
        assertTrue(ui.pendingRows.isEmpty())
        assertTrue(ui.installedRows.isEmpty())
        assertNull(ui.dialog)
        assertTrue(manager.moreToolsPlugins().isEmpty())
    }

    @Test
    fun `same compatible package via local import and browser download stays pending until confirmed`() = runTest {
        val sample = createPluginZip(
            fileName = "vector-graph.oaoplugin",
            manifestJson = compatibleGraphicsManifest(),
            extraEntries = mapOf("ui/index.html" to "<html><body>graph</body></html>"),
        )

        // Path 1: local picker import
        val localManager = PluginManager(File(folder.root, "plugins-local"))
        val localPending = localManager.importFromFile(sample)
        assertNotNull(localPending)
        assertEquals(PluginImportSource.LOCAL_PICKER, localPending!!.source)
        assertTrue(localPending.packageFile.canonicalPath.startsWith(localManager.pendingDir.canonicalPath))
        assertEquals("Vector Graph Viewer", localPending.displayName)
        assertTrue(localManager.state.value.installed.isEmpty())
        assertTrue(localManager.moreToolsPlugins().isEmpty())
        assertEquals(
            "Not installed",
            PluginUiMapper.toScreenUiModel(localManager.state.value, strings).pendingRows.single().statusLabel,
        )

        // Path 2: built-in browser completed download via bridge
        val browserManager = PluginManager(File(folder.root, "plugins-browser"))
        val bridge = PluginBrowserDownloadBridge(browserManager)
        val entry = BrowserTabPool.DownloadEntry(
            id = 42L,
            filename = sample.name,
            destination = sample,
            bytesDone = sample.length(),
            totalBytes = sample.length(),
            state = BrowserTabPool.DownloadState.COMPLETED,
            startedAt = 1_000L,
        )
        val firstIngest = bridge.onDownloadEntriesUpdated(listOf(entry))
        val secondIngest = bridge.onDownloadEntriesUpdated(listOf(entry))
        assertEquals(1, firstIngest.size)
        assertTrue(secondIngest.isEmpty())
        assertEquals(PluginImportSource.BROWSER_DOWNLOAD, firstIngest.single().source)
        assertTrue(browserManager.state.value.installed.isEmpty())
        assertTrue(browserManager.moreToolsPlugins().isEmpty())
    }

    @Test
    fun `check is read-only and decline or close keeps plugin uninstalled`() = runTest {
        val sample = createPluginZip(
            fileName = "graph.oaoplugin",
            manifestJson = compatibleGraphicsManifest(),
            extraEntries = mapOf("ui/index.html" to "<html><body>ok</body></html>"),
        )
        val manager = PluginManager(File(folder.root, "plugins-decline"))
        val pending = manager.importFromFile(sample)!!
        val aiCalls = AtomicInteger(0)
        val inspector = PluginAiInspector { manifest, _ ->
            aiCalls.incrementAndGet()
            AiInspectionOutcome.Compatible(summary = manifest.summary)
        }

        // Check phase MUST NOT extract payload files
        val activeDialog = manager.checkCompatibility(pending.pendingId, defaultHost, inspector)
        assertEquals(1, aiCalls.get())
        assertTrue(activeDialog.verdict.available)
        assertTrue(manager.installedDir.listFiles().orEmpty().isEmpty())

        val dialogUi = PluginUiMapper.toDialogUiModel(activeDialog, strings)
        assertEquals("Plugin Available", dialogUi.title)
        assertTrue(dialogUi.showTopLeftClose)
        assertTrue(dialogUi.isAvailable)
        assertEquals("Install this plugin?", dialogUi.installQuestion)
        assertEquals("Yes", dialogUi.yesLabel)
        assertEquals("No", dialogUi.noLabel)

        // Decline ("No" or top-left "×") leaves plugin pending and uninstalled
        manager.dismissCheckDialog()
        assertNull(manager.state.value.activeDialog)
        assertEquals(1, manager.state.value.pending.size)
        assertTrue(manager.state.value.installed.isEmpty())
        assertTrue(manager.moreToolsPlugins().isEmpty())

        // Installing after dismissal MUST fail until checked again
        val failedInstall = runCatching { manager.confirmInstall(pending.pendingId) }
        assertTrue(failedInstall.isFailure)

        // Re-check and confirm ("Yes")
        manager.checkCompatibility(pending.pendingId, defaultHost, inspector)
        val installed = manager.confirmInstall(pending.pendingId)
        assertEquals("graph-demo", installed.pluginId)
        assertTrue(manager.state.value.pending.isEmpty())
        assertEquals(1, manager.moreToolsPlugins().size)
        assertNotNull(installed.resolveEntryFile())
    }

    @Test
    fun `incompatible and uncertain packages show reason with no install buttons`() = runTest {
        val manager = PluginManager(File(folder.root, "plugins-incompat"))
        val cases = listOf(
            createPluginZip(
                "ios-only.oaoplugin",
                compatibleGraphicsManifest(id = "ios-only", platforms = "[\"ios\"]"),
                mapOf("ui/index.html" to "<html/>"),
            ),
            createPluginZip(
                "too-new.oaoplugin",
                compatibleGraphicsManifest(id = "too-new", minOaoBuild = 999),
                mapOf("ui/index.html" to "<html/>"),
            ),
            createPluginZip(
                "missing-cap.oaoplugin",
                compatibleGraphicsManifest(id = "missing-cap", capabilities = "[\"native.cuda\"]"),
                mapOf("ui/index.html" to "<html/>"),
            ),
            createPluginZip(
                "zip-slip.oaoplugin",
                compatibleGraphicsManifest(id = "zip-slip"),
                mapOf("../evil.sh" to "echo nope", "ui/index.html" to "<html/>"),
            ),
        )

        val alwaysOkInspector = PluginAiInspector { _, _ -> AiInspectionOutcome.Compatible() }
        for (pkg in cases) {
            val pending = manager.importFromFile(pkg)!!
            val dialog = manager.checkCompatibility(pending.pendingId, defaultHost, alwaysOkInspector)
            assertFalse("Expected incompatible for ${pkg.name}", dialog.verdict.available)
            val ui = PluginUiMapper.toDialogUiModel(dialog, strings)
            assertEquals("Plugin Unavailable", ui.title)
            assertTrue(ui.showTopLeftClose)
            assertNull(ui.installQuestion)
            assertNull(ui.yesLabel)
            assertNull(ui.noLabel)
            assertTrue(ui.descriptionBody.contains("Reason:"))
            assertTrue(runCatching { manager.confirmInstall(pending.pendingId) }.isFailure)
            manager.dismissCheckDialog()
        }

        // Uncertain AI response MUST fail closed
        val validPkg = createPluginZip(
            "uncertain.oaoplugin",
            compatibleGraphicsManifest(id = "uncertain-pkg"),
            mapOf("ui/index.html" to "<html/>"),
        )
        val pendingUncertain = manager.importFromFile(validPkg)!!
        val uncertainDialog = manager.checkCompatibility(
            pendingUncertain.pendingId,
            defaultHost,
        ) { _, _ -> AiInspectionOutcome.Uncertain("Could not verify native behavior") }
        assertFalse(uncertainDialog.verdict.available)
        val uncertainUi = PluginUiMapper.toDialogUiModel(uncertainDialog, strings)
        assertEquals("Plugin Unavailable", uncertainUi.title)
        assertNull(uncertainUi.yesLabel)
        assertNull(uncertainUi.noLabel)
        assertTrue(uncertainUi.descriptionBody.contains("Could not verify native behavior"))
        assertTrue(manager.state.value.installed.isEmpty())
    }

    @Test
    fun `more tools order follows install sequence and excludes headless or pending plugins`() = runTest {
        val stoppedIds = mutableListOf<String>()
        val manager = PluginManager(
            baseDir = File(folder.root, "plugins-order"),
            runtimeStopper = { stoppedIds += it },
        )
        val okInspector = PluginAiInspector { _, _ -> AiInspectionOutcome.Compatible() }

        // User novel and export files outside plugin directory
        val novelFile = File(folder.root, "novel/chapter1.txt").apply {
            parentFile?.mkdirs()
            writeText("Chapter 1 immutable content", Charsets.UTF_8)
        }
        val exportFile = File(folder.root, "exports/book.zip").apply {
            parentFile?.mkdirs()
            writeText("exported-archive-bytes", Charsets.UTF_8)
        }

        suspend fun installPkg(fileName: String, manifest: String, entryPath: String? = "ui/index.html") {
            val extras = if (entryPath != null) mapOf(entryPath to "<html>$fileName</html>") else emptyMap()
            val pkg = createPluginZip(fileName, manifest, extras)
            val pending = manager.importFromFile(pkg)!!
            manager.checkCompatibility(pending.pendingId, defaultHost, okInspector)
            manager.confirmInstall(pending.pendingId)
        }

        installPkg("a.oaoplugin", compatibleGraphicsManifest(id = "plugin-a", name = "Alpha Graph"))
        installPkg(
            "h.oaoplugin",
            compatibleGraphicsManifest(id = "plugin-h", name = "Headless Helper", entryKind = "headless", entryPath = ""),
            entryPath = null,
        )
        installPkg("b.oaoplugin", compatibleGraphicsManifest(id = "plugin-b", name = "Beta Chart"))
        installPkg("c.oaoplugin", compatibleGraphicsManifest(id = "plugin-c", name = "Gamma Palette"))

        // Leave one pending package uninstalled
        val pendingPkg = createPluginZip(
            "pending.oaoplugin",
            compatibleGraphicsManifest(id = "plugin-pending", name = "Not Installed Yet"),
            mapOf("ui/index.html" to "<html/>"),
        )
        manager.importFromFile(pendingPkg)

        assertEquals(
            listOf("plugin-a", "plugin-b", "plugin-c"),
            manager.moreToolsPlugins().map { it.pluginId },
        )

        // Uninstall middle plugin B: must stop it, remove icon, keep A before C, preserve user files
        assertTrue(manager.uninstall("plugin-b"))
        assertEquals(listOf("plugin-b"), stoppedIds)
        assertEquals(
            listOf("plugin-a", "plugin-c"),
            manager.moreToolsPlugins().map { it.pluginId },
        )
        assertEquals("Chapter 1 immutable content", novelFile.readText(Charsets.UTF_8))
        assertEquals("exported-archive-bytes", exportFile.readText(Charsets.UTF_8))
    }

    @Test
    fun `unsupported extension is rejected by importer`() {
        val fake = File(folder.root, "not-a-plugin.apk").apply { writeText("abc") }
        val manager = PluginManager(File(folder.root, "plugins-ext"))
        assertNull(manager.importFromFile(fake))
        assertTrue(manager.state.value.pending.isEmpty())
    }
}
