package com.ai.assistance.quro.plugin

import com.ai.assistance.quro.browser.BrowserTabPool
import com.ai.assistance.quro.ui.plugins.PluginSandboxResourceResolver
import com.ai.assistance.quro.ui.plugins.PluginUiMapper
import com.ai.assistance.quro.ui.plugins.PluginUiStrings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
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
            compatibleGraphicsManifest(id = "plugin-h", name = "Headless Helper", entryKind = "headless", entryPath = "worker.js"),
            entryPath = "worker.js",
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

    @Test
    fun `duplicate zip entries and file-dir collisions are rejected`() {
        // ZIP Shadowing: manifest.json and ./manifest.json normalize to the same path
        val shadowZip = File(folder.root, "shadow.oaoplugin")
        ZipOutputStream(FileOutputStream(shadowZip)).use { zos ->
            zos.putNextEntry(ZipEntry("manifest.json"))
            zos.write(compatibleGraphicsManifest(id = "shadow-pkg").toByteArray(Charsets.UTF_8))
            zos.closeEntry()
            zos.putNextEntry(ZipEntry("./manifest.json"))
            zos.write(compatibleGraphicsManifest(id = "shadow-evil").toByteArray(Charsets.UTF_8))
            zos.closeEntry()
            zos.putNextEntry(ZipEntry("ui/index.html"))
            zos.write("<html/>".toByteArray(Charsets.UTF_8))
            zos.closeEntry()
        }
        val shadowInspection = PluginPackageReader.inspectPackage(shadowZip)
        assertTrue(shadowInspection is PluginPackageReader.PackageInspection.Invalid)
        assertEquals(
            "duplicate_entry",
            (shadowInspection as PluginPackageReader.PackageInspection.Invalid).reasonCode,
        )
        assertTrue(
            runCatching {
                PluginPackageReader.extractValidatedPackage(shadowZip, File(folder.root, "out-shadow"))
            }.isFailure,
        )

        // File/directory collision: file `ui` followed by `ui/index.html`
        val collisionZip = File(folder.root, "collision.oaoplugin")
        ZipOutputStream(FileOutputStream(collisionZip)).use { zos ->
            zos.putNextEntry(ZipEntry("manifest.json"))
            zos.write(compatibleGraphicsManifest(id = "collision-pkg").toByteArray(Charsets.UTF_8))
            zos.closeEntry()
            zos.putNextEntry(ZipEntry("ui"))
            zos.write("not a dir".toByteArray(Charsets.UTF_8))
            zos.closeEntry()
            zos.putNextEntry(ZipEntry("ui/index.html"))
            zos.write("<html/>".toByteArray(Charsets.UTF_8))
            zos.closeEntry()
        }
        val collisionInspection = PluginPackageReader.inspectPackage(collisionZip)
        assertTrue(collisionInspection is PluginPackageReader.PackageInspection.Invalid)
        assertEquals(
            "path_conflict",
            (collisionInspection as PluginPackageReader.PackageInspection.Invalid).reasonCode,
        )
        assertTrue(
            runCatching {
                PluginPackageReader.extractValidatedPackage(collisionZip, File(folder.root, "out-collision"))
            }.isFailure,
        )
    }

    @Test
    fun `overwrite install stops existing runtime, preserves order, and keeps old install intact on failure`() = runTest {
        val stoppedIds = mutableListOf<String>()
        val manager = PluginManager(
            baseDir = File(folder.root, "plugins-upgrade"),
            runtimeStopper = { stoppedIds += it },
        )
        val okInspector = PluginAiInspector { _, _ -> AiInspectionOutcome.Compatible() }

        // Install v1 and a second plugin so we can verify installSequence stays unchanged
        val v1Pkg = createPluginZip(
            "graph-v1.oaoplugin",
            compatibleGraphicsManifest(id = "graph-demo", version = "1.0.0"),
            mapOf("ui/index.html" to "<html>v1-body</html>"),
        )
        val p1 = manager.importFromFile(v1Pkg)!!
        manager.checkCompatibility(p1.pendingId, defaultHost, okInspector)
        val installedV1 = manager.confirmInstall(p1.pendingId)

        val otherPkg = createPluginZip(
            "other.oaoplugin",
            compatibleGraphicsManifest(id = "other-plugin", name = "Other"),
            mapOf("ui/index.html" to "<html>other</html>"),
        )
        val pOther = manager.importFromFile(otherPkg)!!
        manager.checkCompatibility(pOther.pendingId, defaultHost, okInspector)
        manager.confirmInstall(pOther.pendingId)

        // Attempt a corrupted upgrade: tamper pending file after check so confirmInstall fails
        val badUpgradePkg = createPluginZip(
            "graph-bad.oaoplugin",
            compatibleGraphicsManifest(id = "graph-demo", version = "1.5.0"),
            mapOf("ui/index.html" to "<html>bad</html>"),
        )
        val pBad = manager.importFromFile(badUpgradePkg)!!
        manager.checkCompatibility(pBad.pendingId, defaultHost, okInspector)
        pBad.packageFile.writeBytes("corrupted-bytes".toByteArray(Charsets.UTF_8))
        assertTrue(runCatching { manager.confirmInstall(pBad.pendingId) }.isFailure)
        assertTrue("Failed pre-swap upgrade must not stop existing plugin", stoppedIds.isEmpty())
        assertEquals("<html>v1-body</html>", installedV1.resolveEntryFile()!!.readText(Charsets.UTF_8))

        // Now perform a valid v2 upgrade: old runtime MUST be stopped and sequence preserved
        val v2Pkg = createPluginZip(
            "graph-v2.oaoplugin",
            compatibleGraphicsManifest(id = "graph-demo", version = "2.0.0"),
            mapOf("ui/index.html" to "<html>v2-body</html>"),
        )
        val p2 = manager.importFromFile(v2Pkg)!!
        manager.checkCompatibility(p2.pendingId, defaultHost, okInspector)
        val installedV2 = manager.confirmInstall(p2.pendingId)
        assertEquals(listOf("graph-demo"), stoppedIds)
        assertEquals(installedV1.installSequence, installedV2.installSequence)
        assertEquals("2.0.0", installedV2.version)
        assertEquals("<html>v2-body</html>", installedV2.resolveEntryFile()!!.readText(Charsets.UTF_8))
        assertEquals(listOf("graph-demo", "other-plugin"), manager.moreToolsPlugins().map { it.pluginId })
    }

    @Test
    fun `coroutine cancellation propagates and resets checkingPendingId without error dialog`() = runTest {
        val sample = createPluginZip(
            "cancel-check.oaoplugin",
            compatibleGraphicsManifest(id = "cancel-demo"),
            mapOf("ui/index.html" to "<html/>"),
        )
        val manager = PluginManager(File(folder.root, "plugins-cancel"))
        val pending = manager.importFromFile(sample)!!

        val cancellingInspector = PluginAiInspector { _, _ ->
            throw CancellationException("user left screen")
        }

        try {
            manager.checkCompatibility(pending.pendingId, defaultHost, cancellingInspector)
            fail("Expected CancellationException to propagate")
        } catch (_: CancellationException) {
            // Expected
        }

        assertNull("checkingPendingId must be reset in finally", manager.state.value.checkingPendingId)
        assertNull("cancellation must not pop an unavailable error dialog", manager.state.value.activeDialog)
    }

    @Test
    fun `registry load ignores tampered pending packagePath outside pendingDir`() {
        val baseDir = File(folder.root, "plugins-tamper").apply { mkdirs() }
        val outsideFile = File(folder.root, "novel/secret.oaoplugin").apply {
            parentFile?.mkdirs()
            writeText("precious-user-file", Charsets.UTF_8)
        }

        val tamperedRegistry = JSONObject().apply {
            put("nextSequence", 1)
            put(
                "pending",
                JSONArray().put(
                    JSONObject().apply {
                        put("pendingId", "pending_evil")
                        put("fileName", outsideFile.name)
                        put("packagePath", outsideFile.absolutePath)
                        put("displayName", "Evil Escape")
                        put("summary", "should be ignored")
                        put("source", "local_picker")
                        put("addedAtMs", 1L)
                    },
                ),
            )
            put("installed", JSONArray())
        }
        File(baseDir, "registry.json").writeText(tamperedRegistry.toString(2), Charsets.UTF_8)

        val manager = PluginManager(baseDir)
        assertTrue(manager.state.value.pending.isEmpty())
        assertTrue("External file must remain untouched", outsideFile.isFile)
        assertEquals("precious-user-file", outsideFile.readText(Charsets.UTF_8))
    }

    @Test
    fun `browser download bridge retries when destination is initially null and deduplicates after success`() {
        val sample = createPluginZip(
            "bridge-retry.oaoplugin",
            compatibleGraphicsManifest(id = "bridge-retry"),
            mapOf("ui/index.html" to "<html/>"),
        )
        val manager = PluginManager(File(folder.root, "plugins-bridge-retry"))
        val bridge = PluginBrowserDownloadBridge(manager)

        val notReadyEntry = BrowserTabPool.DownloadEntry(
            id = 99L,
            filename = sample.name,
            destination = null,
            bytesDone = sample.length(),
            totalBytes = sample.length(),
            state = BrowserTabPool.DownloadState.COMPLETED,
            startedAt = 1_000L,
        )
        assertTrue(bridge.onDownloadEntriesUpdated(listOf(notReadyEntry)).isEmpty())

        val readyEntry = notReadyEntry.copy(destination = sample)
        val ingested = bridge.onDownloadEntriesUpdated(listOf(readyEntry))
        assertEquals(1, ingested.size)
        assertEquals(PluginImportSource.BROWSER_DOWNLOAD, ingested.single().source)

        // Subsequent updates for the same already-ingested download id are deduplicated
        assertTrue(bridge.onDownloadEntriesUpdated(listOf(readyEntry)).isEmpty())
    }

    @Test
    fun `sandbox resource resolver enforces origin, method, containment, csp, and binary encoding`() {
        val pluginRoot = File(folder.root, "sandbox-root").apply { mkdirs() }
        val htmlFile = File(pluginRoot, "ui/index.html").apply {
            parentFile?.mkdirs()
            writeText("<html>ok</html>", Charsets.UTF_8)
        }
        val outside = File(folder.root, "outside.txt").apply { writeText("secret", Charsets.UTF_8) }

        assertTrue(PluginSandboxResourceResolver.isAllowedSandboxOrigin("https", "oao-plugin.local", -1, null))
        assertFalse(PluginSandboxResourceResolver.isAllowedSandboxOrigin("http", "oao-plugin.local", -1, null))
        assertFalse(PluginSandboxResourceResolver.isAllowedSandboxOrigin("https", "evil.example", -1, null))
        assertFalse(PluginSandboxResourceResolver.isAllowedSandboxOrigin("https", "oao-plugin.local", 8443, null))
        assertFalse(PluginSandboxResourceResolver.isAllowedSandboxOrigin("https", "oao-plugin.local", -1, "user"))

        assertTrue(PluginSandboxResourceResolver.isAllowedMethod("GET"))
        assertTrue(PluginSandboxResourceResolver.isAllowedMethod(null))
        assertFalse(PluginSandboxResourceResolver.isAllowedMethod("POST"))
        assertFalse(PluginSandboxResourceResolver.isAllowedMethod("PUT"))

        assertEquals(
            htmlFile.canonicalFile,
            PluginSandboxResourceResolver.resolveSafeLocalFile(pluginRoot, "/ui/index.html"),
        )
        assertNull(PluginSandboxResourceResolver.resolveSafeLocalFile(pluginRoot, "/../${outside.name}"))
        assertNull(PluginSandboxResourceResolver.resolveSafeLocalFile(pluginRoot, "/ui/missing.js"))

        // Text types get UTF-8; binary assets MUST get null encoding
        assertEquals("text/html" to "UTF-8", PluginSandboxResourceResolver.resolveMimeAndEncoding("html"))
        assertEquals("application/javascript" to "UTF-8", PluginSandboxResourceResolver.resolveMimeAndEncoding("js"))
        assertEquals("image/svg+xml" to "UTF-8", PluginSandboxResourceResolver.resolveMimeAndEncoding("svg"))
        assertEquals("image/png" to null, PluginSandboxResourceResolver.resolveMimeAndEncoding("png"))
        assertEquals("font/woff2" to null, PluginSandboxResourceResolver.resolveMimeAndEncoding("woff2"))
        assertEquals("application/wasm" to null, PluginSandboxResourceResolver.resolveMimeAndEncoding("wasm"))
        assertEquals("application/octet-stream" to null, PluginSandboxResourceResolver.resolveMimeAndEncoding("bin"))

        val headers = PluginSandboxResourceResolver.SANDBOX_RESPONSE_HEADERS
        assertTrue(headers["Content-Security-Policy"]!!.contains("default-src 'self'"))
        assertEquals("nosniff", headers["X-Content-Type-Options"])
        assertEquals("no-referrer", headers["Referrer-Policy"])
    }

    @Test
    fun `registry write failure rolls back upgrade and preserves old plugin and pending package`() = runTest {
        val baseDir = File(folder.root, "plugins-reg-fail")
        var failNextRegistryWrite = false
        var clockValue = 1_000L
        val manager = PluginManager(
            baseDir = baseDir,
            clock = { clockValue++ },
            registryWriter = { target, content ->
                if (failNextRegistryWrite) {
                    throw java.io.IOException("simulated registry write failure")
                }
                PluginManager.atomicWriteTextFile(target, content)
            },
        )
        val okInspector = PluginAiInspector { _, _ -> AiInspectionOutcome.Compatible() }

        // Install v1 cleanly
        val v1Pkg = createPluginZip(
            "tx-v1.oaoplugin",
            compatibleGraphicsManifest(id = "tx-demo", version = "1.0.0"),
            mapOf("ui/index.html" to "<html>v1-intact</html>"),
        )
        val p1 = manager.importFromFile(v1Pkg)!!
        manager.checkCompatibility(p1.pendingId, defaultHost, okInspector)
        val installedV1 = manager.confirmInstall(p1.pendingId)

        // Stage v2 and fail registry.json persistence during confirmInstall
        val v2Pkg = createPluginZip(
            "tx-v2.oaoplugin",
            compatibleGraphicsManifest(id = "tx-demo", version = "2.0.0"),
            mapOf("ui/index.html" to "<html>v2-uncommitted</html>"),
        )
        val p2 = manager.importFromFile(v2Pkg)!!
        manager.checkCompatibility(p2.pendingId, defaultHost, okInspector)

        failNextRegistryWrite = true
        assertTrue(runCatching { manager.confirmInstall(p2.pendingId) }.isFailure)
        failNextRegistryWrite = false

        // Disk, in-memory state, and pending package MUST all stay at v1 / pending intact
        assertEquals("1.0.0", manager.findInstalled("tx-demo")?.version)
        assertEquals("<html>v1-intact</html>", installedV1.resolveEntryFile()!!.readText(Charsets.UTF_8))
        assertTrue("Pending package must survive failed registry commit", p2.packageFile.isFile)
        assertTrue(manager.state.value.pending.any { it.pendingId == p2.pendingId })
        assertFalse(File(baseDir, PluginManager.TX_JOURNAL_FILE_NAME).exists())

        // After restart, v1 and pending v2 remain consistent
        val restarted = PluginManager(baseDir)
        assertEquals("1.0.0", restarted.findInstalled("tx-demo")?.version)
        assertEquals("<html>v1-intact</html>", restarted.findInstalled("tx-demo")!!.resolveEntryFile()!!.readText(Charsets.UTF_8))
        assertTrue(restarted.state.value.pending.any { it.sha256 == p2.sha256 })
    }

    @Test
    fun `restart after interruption post-backup restores old plugin cleanly`() = runTest {
        val baseDir = File(folder.root, "plugins-crash-backup")
        var clockValue = 2_000L
        val manager = PluginManager(baseDir = baseDir, clock = { clockValue++ })
        val okInspector = PluginAiInspector { _, _ -> AiInspectionOutcome.Compatible() }

        val v1Pkg = createPluginZip(
            "crash-v1.oaoplugin",
            compatibleGraphicsManifest(id = "crash-demo", version = "1.0.0"),
            mapOf("ui/index.html" to "<html>v1-safe</html>"),
        )
        val p1 = manager.importFromFile(v1Pkg)!!
        manager.checkCompatibility(p1.pendingId, defaultHost, okInspector)
        manager.confirmInstall(p1.pendingId)

        // Simulate crash AFTER moving targetDir -> .backup-* and BEFORE promoting .staging-*
        val targetDir = File(manager.installedDir, "crash-demo")
        val backupDir = File(manager.installedDir, ".backup-crash-demo-sim")
        val stagingDir = File(manager.installedDir, ".staging-crash-demo-sim")
        assertTrue(targetDir.renameTo(backupDir))
        stagingDir.mkdirs()
        File(stagingDir, "partial.txt").writeText("half-extracted", Charsets.UTF_8)

        val journal = JSONObject().apply {
            put("pluginId", "crash-demo")
            put("targetDirName", "crash-demo")
            put("stagingDirName", stagingDir.name)
            put("backupDirName", backupDir.name)
            put("hadExistingTarget", true)
            put("newVersion", "2.0.0")
            put("installedAtMs", 99_999L)
        }
        File(baseDir, PluginManager.TX_JOURNAL_FILE_NAME).writeText(journal.toString(2), Charsets.UTF_8)

        // Restart triggers recovery: old v1 MUST be restored and journal/staging removed
        val restarted = PluginManager(baseDir)
        val restored = restarted.findInstalled("crash-demo")
        assertNotNull("Old plugin must be restored from backup on restart", restored)
        assertEquals("1.0.0", restored!!.version)
        assertEquals("<html>v1-safe</html>", restored.resolveEntryFile()!!.readText(Charsets.UTF_8))
        assertFalse(backupDir.exists())
        assertFalse(stagingDir.exists())
        assertFalse(File(baseDir, PluginManager.TX_JOURNAL_FILE_NAME).exists())
    }

    @Test
    fun `restart after interruption post-promote rolls back uncommitted version to backup`() = runTest {
        val baseDir = File(folder.root, "plugins-crash-promote")
        var clockValue = 3_000L
        val manager = PluginManager(baseDir = baseDir, clock = { clockValue++ })
        val okInspector = PluginAiInspector { _, _ -> AiInspectionOutcome.Compatible() }

        val v1Pkg = createPluginZip(
            "promote-v1.oaoplugin",
            compatibleGraphicsManifest(id = "promote-demo", version = "1.0.0"),
            mapOf("ui/index.html" to "<html>v1-committed</html>"),
        )
        val p1 = manager.importFromFile(v1Pkg)!!
        manager.checkCompatibility(p1.pendingId, defaultHost, okInspector)
        manager.confirmInstall(p1.pendingId)

        // Simulate crash AFTER promoting v2 into targetDir and BEFORE updating registry.json
        val targetDir = File(manager.installedDir, "promote-demo")
        val backupDir = File(manager.installedDir, ".backup-promote-demo-sim")
        assertTrue(targetDir.renameTo(backupDir))
        File(targetDir, "ui").mkdirs()
        File(targetDir, "ui/index.html").writeText("<html>v2-uncommitted</html>", Charsets.UTF_8)

        val journal = JSONObject().apply {
            put("pluginId", "promote-demo")
            put("targetDirName", "promote-demo")
            put("stagingDirName", ".staging-promote-demo-sim")
            put("backupDirName", backupDir.name)
            put("hadExistingTarget", true)
            put("newVersion", "2.0.0")
            put("installedAtMs", 88_888L)
        }
        File(baseDir, PluginManager.TX_JOURNAL_FILE_NAME).writeText(journal.toString(2), Charsets.UTF_8)

        val restarted = PluginManager(baseDir)
        val restored = restarted.findInstalled("promote-demo")
        assertNotNull(restored)
        assertEquals("1.0.0", restored!!.version)
        assertEquals("<html>v1-committed</html>", restored.resolveEntryFile()!!.readText(Charsets.UTF_8))
        assertFalse(backupDir.exists())
        assertFalse(File(baseDir, PluginManager.TX_JOURNAL_FILE_NAME).exists())
    }

    @Test
    fun `recovery failure preserves backup directory and journal instead of deleting them`() {
        val baseDir = File(folder.root, "plugins-preserve-backup").apply { mkdirs() }
        val installedDir = File(baseDir, "installed").apply { mkdirs() }
        val orphanBackup = File(installedDir, ".backup-keep-me-123").apply {
            mkdirs()
            File(this, "keep.txt").writeText("must-not-be-deleted", Charsets.UTF_8)
        }
        val journalFile = File(baseDir, PluginManager.TX_JOURNAL_FILE_NAME).apply {
            writeText("{corrupt-journal", Charsets.UTF_8)
        }

        // Restarting with a corrupt journal MUST NOT delete backups or the journal
        PluginManager(baseDir)
        assertTrue("Backup directory must be preserved on recovery failure", orphanBackup.isDirectory)
        assertEquals("must-not-be-deleted", File(orphanBackup, "keep.txt").readText(Charsets.UTF_8))
        assertTrue("Corrupt journal must be preserved for inspection", journalFile.isFile)
    }

    @Test
    fun `restart after crash post-registry-commit cleans up committed pending package and preserves uninstalled pending packages`() = runTest {
        val baseDir = File(folder.root, "plugins-post-commit-crash")
        var clockValue = 4_000L
        var crashOnce = true
        val manager = PluginManager(
            baseDir = baseDir,
            clock = { clockValue++ },
            onPostCommitBeforeCleanup = {
                if (crashOnce) {
                    crashOnce = false
                    throw IllegalStateException("simulated crash before pending cleanup")
                }
            },
        )
        val okInspector = PluginAiInspector { _, _ -> AiInspectionOutcome.Compatible() }

        val pkgA = createPluginZip(
            "committed-a.oaoplugin",
            compatibleGraphicsManifest(id = "committed-a", version = "1.0.0"),
            mapOf("ui/index.html" to "<html>a-installed</html>"),
        )
        val pkgB = createPluginZip(
            "uninstalled-b.oaoplugin",
            compatibleGraphicsManifest(id = "uninstalled-b", version = "1.0.0"),
            mapOf("ui/index.html" to "<html>b-pending</html>"),
        )
        val pendingA = manager.importFromFile(pkgA)!!
        val pendingB = manager.importFromFile(pkgB)!!
        val droppedC = createPluginZip(
            "dropped-c.oaoplugin",
            compatibleGraphicsManifest(id = "dropped-c", version = "1.0.0"),
            mapOf("ui/index.html" to "<html>c-dropped</html>"),
        ).copyTo(File(manager.pendingDir, "dropped-c.oaoplugin"), overwrite = true)

        manager.checkCompatibility(pendingA.pendingId, defaultHost, okInspector)
        assertTrue(runCatching { manager.confirmInstall(pendingA.pendingId) }.isFailure)

        // Immediately after crash: pending package A and journal remain on disk with exact tracking fields.
        val journalFile = File(baseDir, PluginManager.TX_JOURNAL_FILE_NAME)
        assertTrue("Committed pending package should still exist at simulated crash point", pendingA.packageFile.isFile)
        assertTrue("Transaction journal should still exist at simulated crash point", journalFile.isFile)
        val journalJson = JSONObject(journalFile.readText(Charsets.UTF_8))
        assertEquals(pendingA.packageFile.canonicalFile.name, journalJson.getString("pendingFileName"))
        assertEquals(pendingA.sha256, journalJson.getString("pendingSha256"))

        // Restart triggers committed recovery BEFORE scanPendingDirectoryLocked().
        val restarted = PluginManager(baseDir)
        val installedA = restarted.findInstalled("committed-a")
        assertNotNull(installedA)
        assertEquals("<html>a-installed</html>", installedA!!.resolveEntryFile()!!.readText(Charsets.UTF_8))
        assertFalse("Committed pending package must be removed during recovery", pendingA.packageFile.exists())
        assertFalse("Journal must be removed after recovery completes", journalFile.exists())
        assertFalse(
            "Already-installed package must NOT be re-listed as pending",
            restarted.state.value.pending.any { it.sha256 == pendingA.sha256 },
        )
        assertTrue("Uninstalled imported package B must survive", pendingB.packageFile.isFile)
        assertTrue(restarted.state.value.pending.any { it.sha256 == pendingB.sha256 })
        assertTrue("Uninstalled dropped package C must survive", droppedC.isFile)
        assertTrue(restarted.state.value.pending.any { it.fileName == "dropped-c.oaoplugin" })
    }

    @Test
    fun `restart after upgrade crash post-registry-commit cleans up backup and committed v2 pending package`() = runTest {
        val baseDir = File(folder.root, "plugins-upgrade-post-commit-crash")
        var clockValue = 5_000L
        var crashNextCommit = false
        val manager = PluginManager(
            baseDir = baseDir,
            clock = { clockValue++ },
            onPostCommitBeforeCleanup = {
                if (crashNextCommit) {
                    crashNextCommit = false
                    throw IllegalStateException("simulated upgrade crash before cleanup")
                }
            },
        )
        val okInspector = PluginAiInspector { _, _ -> AiInspectionOutcome.Compatible() }

        val v1Pkg = createPluginZip(
            "upg-v1.oaoplugin",
            compatibleGraphicsManifest(id = "upg-demo", version = "1.0.0"),
            mapOf("ui/index.html" to "<html>v1-old</html>"),
        )
        val p1 = manager.importFromFile(v1Pkg)!!
        manager.checkCompatibility(p1.pendingId, defaultHost, okInspector)
        manager.confirmInstall(p1.pendingId)

        val v2Pkg = createPluginZip(
            "upg-v2.oaoplugin",
            compatibleGraphicsManifest(id = "upg-demo", version = "2.0.0"),
            mapOf("ui/index.html" to "<html>v2-new</html>"),
        )
        val otherPkg = createPluginZip(
            "upg-other.oaoplugin",
            compatibleGraphicsManifest(id = "upg-other", version = "1.0.0"),
            mapOf("ui/index.html" to "<html>other-pending</html>"),
        )
        val p2 = manager.importFromFile(v2Pkg)!!
        val pOther = manager.importFromFile(otherPkg)!!
        manager.checkCompatibility(p2.pendingId, defaultHost, okInspector)

        crashNextCommit = true
        assertTrue(runCatching { manager.confirmInstall(p2.pendingId) }.isFailure)

        val journalFile = File(baseDir, PluginManager.TX_JOURNAL_FILE_NAME)
        assertTrue(journalFile.isFile)
        assertTrue(p2.packageFile.isFile)

        val restarted = PluginManager(baseDir)
        val installed = restarted.findInstalled("upg-demo")
        assertNotNull(installed)
        assertEquals("2.0.0", installed!!.version)
        assertEquals("<html>v2-new</html>", installed.resolveEntryFile()!!.readText(Charsets.UTF_8))
        assertFalse("Committed v2 pending package must be cleaned up", p2.packageFile.exists())
        assertFalse("Journal must be cleaned up", journalFile.exists())
        val leftoverBackups = restarted.installedDir.listFiles()?.filter { it.name.startsWith(PluginManager.BACKUP_PREFIX) }.orEmpty()
        assertTrue("Backup dirs must be cleaned up after committed upgrade recovery", leftoverBackups.isEmpty())
        assertFalse(restarted.state.value.pending.any { it.sha256 == p2.sha256 })
        assertTrue("Uninstalled other pending package must be preserved", pOther.packageFile.isFile)
        assertTrue(restarted.state.value.pending.any { it.sha256 == pOther.sha256 })
    }

    @Test
    fun `committed recovery does not delete pending file when sha256 does not match journal`() = runTest {
        val baseDir = File(folder.root, "plugins-sha-mismatch")
        var clockValue = 6_000L
        val manager = PluginManager(baseDir = baseDir, clock = { clockValue++ })
        val okInspector = PluginAiInspector { _, _ -> AiInspectionOutcome.Compatible() }

        val pkgA = createPluginZip(
            "sha-a.oaoplugin",
            compatibleGraphicsManifest(id = "sha-demo", version = "1.0.0"),
            mapOf("ui/index.html" to "<html>installed-v1</html>"),
        )
        val p1 = manager.importFromFile(pkgA)!!
        manager.checkCompatibility(p1.pendingId, defaultHost, okInspector)
        val installed = manager.confirmInstall(p1.pendingId)

        // Drop a different uninstalled package sharing the exact filename referenced by the journal.
        val replacementName = "shared-name.oaoplugin"
        val differentPkg = createPluginZip(
            replacementName,
            compatibleGraphicsManifest(id = "sha-different", version = "2.0.0"),
            mapOf("ui/index.html" to "<html>different-uninstalled</html>"),
        ).copyTo(File(manager.pendingDir, replacementName), overwrite = true)

        val journal = JSONObject().apply {
            put("pluginId", installed.pluginId)
            put("targetDirName", installed.pluginId)
            put("stagingDirName", ".staging-sha-demo-sim")
            put("hadExistingTarget", false)
            put("newVersion", installed.version)
            put("installedAtMs", installed.installedAtMs)
            put("pendingFileName", replacementName)
            put("pendingSha256", "0000000000000000000000000000000000000000000000000000000000000000")
        }
        val journalFile = File(baseDir, PluginManager.TX_JOURNAL_FILE_NAME)
        journalFile.writeText(journal.toString(2), Charsets.UTF_8)

        val restarted = PluginManager(baseDir)
        assertTrue("Pending package with mismatched sha256 MUST NOT be deleted", differentPkg.isFile)
        assertTrue(restarted.state.value.pending.any { it.fileName == replacementName })
        assertFalse(journalFile.exists())
    }

    @Test
    fun `committed recovery rejects journal with unsafe pendingFileName path traversal`() {
        val baseDir = File(folder.root, "plugins-traversal-guard").apply { mkdirs() }
        val installedDir = File(baseDir, "installed").apply { mkdirs() }
        val outsideFile = File(baseDir, "outside.oaoplugin").apply {
            writeText("do-not-delete-outside", Charsets.UTF_8)
        }
        val backupDir = File(installedDir, ".backup-traversal-123").apply {
            mkdirs()
            File(this, "keep.txt").writeText("backup-must-stay", Charsets.UTF_8)
        }
        val journal = JSONObject().apply {
            put("pluginId", "trav-demo")
            put("targetDirName", "trav-demo")
            put("stagingDirName", ".staging-trav-demo-123")
            put("backupDirName", backupDir.name)
            put("hadExistingTarget", true)
            put("newVersion", "1.0.0")
            put("installedAtMs", 7_777L)
            put("pendingFileName", "../outside.oaoplugin")
        }
        val journalFile = File(baseDir, PluginManager.TX_JOURNAL_FILE_NAME).apply {
            writeText(journal.toString(2), Charsets.UTF_8)
        }

        PluginManager(baseDir)
        assertTrue("Outside file must never be deleted", outsideFile.isFile)
        assertEquals("do-not-delete-outside", outsideFile.readText(Charsets.UTF_8))
        assertTrue("Invalid journal must be preserved", journalFile.isFile)
        assertTrue("Backup directory must be preserved when journal is invalid", backupDir.isDirectory)
    }
}
