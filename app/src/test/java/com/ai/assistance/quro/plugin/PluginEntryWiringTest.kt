package com.ai.assistance.quro.plugin

import com.ai.assistance.quro.ProductionSources
import com.ai.assistance.quro.browser.BrowserTabPool
import com.ai.assistance.quro.ui.more.MoreToolEntry
import com.ai.assistance.quro.ui.more.MoreToolsCatalog
import com.ai.assistance.quro.ui.navigation.Routes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * [T-oao-plugin-system] Phase 2 shared-entry wiring regression tests:
 * - BrowserTabPool.finishDownload routes completed `.oaoplugin` files into pending only
 * - Filename normalization preserves `.oaoplugin` when MIME guessing appends `.bin`/`.zip`
 * - Unique "Settings -> Plugins" entry without touching Storage/Network/Permissions ordering
 * - MoreToolsScreen embeds installed plugins section without duplicating manager entry
 * - AppNavigation wires Routes.PLUGINS, Routes.PLUGIN_FEATURE, built-in BrowserSheet & cleanup
 * - Trilingual strings_plugins.xml define `plugins_settings_subtitle`
 */
@RunWith(RobolectricTestRunner::class)
class PluginEntryWiringTest {

    @get:Rule
    val folder = TemporaryFolder()

    private fun createSamplePluginZip(fileName: String, id: String = "browser-demo"): File {
        val file = File(folder.root, fileName)
        val manifest = """
            {
              "formatVersion": 1,
              "id": "$id",
              "name": "Browser Demo Plugin",
              "version": "1.0.0",
              "summary": "Demo graphics plugin downloaded from built-in browser.",
              "minOaoVersionCode": 1,
              "minAndroidSdk": 24,
              "platforms": ["android"],
              "supportedAbis": ["arm64-v8a"],
              "requiredCapabilities": ["ui.html"],
              "entry": {
                "kind": "html",
                "title": "Browser Demo",
                "path": "ui/index.html"
              }
            }
        """.trimIndent()
        ZipOutputStream(FileOutputStream(file)).use { zos ->
            zos.putNextEntry(ZipEntry("manifest.json"))
            zos.write(manifest.toByteArray(Charsets.UTF_8))
            zos.closeEntry()
            zos.putNextEntry(ZipEntry("ui/index.html"))
            zos.write("<html><body>ok</body></html>".toByteArray(Charsets.UTF_8))
            zos.closeEntry()
        }
        return file
    }

    @Test
    fun `browser finishDownload routes completed oaoplugin into pending only and ignores other files`() {
        val baseDir = File(folder.root, "plugins-browser-wiring")
        val manager = PluginManager(baseDir)
        val bridge = PluginBrowserDownloadBridge(manager)
        val pool = BrowserTabPool(RuntimeEnvironment.getApplication())
        pool.onPluginPackageDownloaded = { file ->
            bridge.onDownloadFileCompleted(file)
        }

        val pluginFile = createSamplePluginZip("community-chart.oaoplugin")
        val txtFile = File(folder.root, "notes.txt").apply {
            writeText("not a plugin", Charsets.UTF_8)
        }

        pool.finishDownload(1L, pluginFile)
        pool.finishDownload(2L, txtFile)

        val pending = manager.state.value.pending
        assertEquals(1, pending.size)
        assertEquals("community-chart.oaoplugin", pending[0].fileName)
        assertEquals(PluginImportSource.BROWSER_DOWNLOAD, pending[0].source)
        assertTrue(
            "Browser downloads must NEVER auto-install or auto-run",
            manager.state.value.installed.isEmpty(),
        )
    }

    @Test
    fun `normalizeDownloadedFileName preserves oaoplugin suffix across common MIME guesses`() {
        assertEquals(
            "chart.oaoplugin",
            BrowserTabPool.normalizeDownloadedFileName(
                guessedName = "chart.oaoplugin",
                url = "https://example.com/chart.oaoplugin",
                contentDisposition = null,
            ),
        )
        assertEquals(
            "chart.oaoplugin",
            BrowserTabPool.normalizeDownloadedFileName(
                guessedName = "chart.oaoplugin.bin",
                url = "https://example.com/download?id=1",
                contentDisposition = null,
            ),
        )
        assertEquals(
            "pack.oaoplugin",
            BrowserTabPool.normalizeDownloadedFileName(
                guessedName = "downloadfile.bin",
                url = "https://example.com/api/dl",
                contentDisposition = "attachment; filename=\"pack.oaoplugin\"",
            ),
        )
        assertEquals(
            "report.pdf",
            BrowserTabPool.normalizeDownloadedFileName(
                guessedName = "report.pdf",
                url = "https://example.com/report.pdf",
                contentDisposition = null,
            ),
        )
    }

    @Test
    fun `settings exposes unique plugins entry without breaking existing section order`() {
        val settingsSrc = ProductionSources.read("ui/settings/SettingsScreen.kt")
        assertEquals(1, settingsSrc.split("onClick = onPluginsClick").size - 1)
        val runtimeIdx = settingsSrc.indexOf("// -- Agent Runtime --")
        val pluginsIdx = settingsSrc.indexOf("// -- Plugins --")
        val storageIdx = settingsSrc.indexOf("// -- Storage --")
        val networkIdx = settingsSrc.indexOf("// -- Network --")
        val permissionsIdx = settingsSrc.indexOf("// -- Permissions --")
        assertTrue(runtimeIdx in 0 until pluginsIdx)
        assertTrue(pluginsIdx in 0 until storageIdx)
        assertTrue(storageIdx in 0 until networkIdx)
        assertTrue(networkIdx in 0 until permissionsIdx)
        assertTrue(settingsSrc.contains("R.string.plugins_title"))
        assertTrue(settingsSrc.contains("R.string.plugins_settings_subtitle"))
    }

    @Test
    fun `more tools embeds installed plugins section without duplicating manager entry`() {
        assertEquals(
            listOf(MoreToolEntry.NOVEL_WRITING, MoreToolEntry.RELATION_GRAPH),
            MoreToolsCatalog.entries,
        )
        val moreSrc = ProductionSources.read("ui/more/MoreToolsScreen.kt")
        assertTrue(moreSrc.contains("MoreToolsInstalledPluginsSection("))
        assertTrue(moreSrc.contains("onOpenPlugin = onOpenPlugin"))
        assertFalse(moreSrc.contains("Routes.PLUGINS"))
        assertFalse(moreSrc.contains("PluginsSettingsScreen"))
    }

    @Test
    fun `app navigation wires routes, shared manager, built-in browser cleanup, and feature screen`() {
        assertEquals("plugins", Routes.PLUGINS)
        assertEquals("plugin_feature/{pluginId}", Routes.PLUGIN_FEATURE)
        assertEquals("plugin_feature/a%2Fb", Routes.pluginFeature("a/b"))

        val navSrc = ProductionSources.read("ui/navigation/AppNavigation.kt")
        assertTrue(navSrc.contains("PluginManager.forContext(context)"))
        assertTrue(navSrc.contains("LlmPluginAiInspector("))
        assertTrue(navSrc.contains("onPluginsClick = { navController.safeNavigate(Routes.PLUGINS) }"))
        assertTrue(navSrc.contains("navController.safeNavigate(Routes.pluginFeature(pluginId))"))
        assertTrue(navSrc.contains("composable(Routes.PLUGINS)"))
        assertTrue(navSrc.contains("marketCommunityUrl = null"))
        assertTrue(navSrc.contains("BrowserSheet("))
        assertTrue(navSrc.contains("marketBrowserPool?.destroyAllTabs()"))
        assertTrue(navSrc.contains("route = Routes.PLUGIN_FEATURE"))
        assertTrue(navSrc.contains("PluginFeatureScreen("))
    }

    @Test
    fun `browser tab pool wires finishDownload to bridge lazily and keeps weak eviction loop`() {
        val poolSrc = ProductionSources.read("browser/BrowserTabPool.kt")
        assertTrue(poolSrc.contains("onPluginPackageDownloaded(dest)"))
        assertTrue(poolSrc.contains("PluginBrowserDownloadBridge("))
        assertTrue(poolSrc.contains("PluginManager.forContext(context)"))
        assertTrue(poolSrc.contains("evictionJob = startEvictionLoop(evictionScope, java.lang.ref.WeakReference(this))"))
    }

    @Test
    fun `trilingual plugin strings contain settings subtitle`() {
        for (dir in listOf("values", "values-zh", "values-zh-rTW")) {
            val xml = File(ProductionSources.resDir, "$dir/strings_plugins.xml").readText(Charsets.UTF_8)
            assertTrue("$dir missing plugins_title", xml.contains("name=\"plugins_title\""))
            assertTrue("$dir missing plugins_settings_subtitle", xml.contains("name=\"plugins_settings_subtitle\""))
        }
    }
}
