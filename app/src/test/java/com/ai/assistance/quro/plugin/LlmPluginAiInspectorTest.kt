package com.ai.assistance.quro.plugin

import com.ai.assistance.quro.ProductionSources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [T-oao-plugin-system] Unit tests for [LlmPluginAiInspector] prompt & fail-closed
 * response parsing, plus source-level guards for the new `ui/plugins/` screens.
 */
class LlmPluginAiInspectorTest {

    @Test
    fun `prompt includes metadata and forbids rejecting non-novel plugins`() {
        val manifest = PluginManifest(
            formatVersion = 1,
            id = "svg-viewer",
            name = "SVG Viewer",
            version = "1.0.0",
            summary = "Displays SVG diagrams",
            compatibility = PluginCompatibilitySpec(platforms = setOf("android")),
            entry = PluginEntrySpec(PluginEntryKind.HTML, "ui/index.html", "SVG Viewer"),
        )
        val host = OaoHostEnvironment("1.21", 43, 35, setOf("arm64-v8a"))
        val prompt = LlmPluginAiInspector.buildUserPrompt(manifest, host)

        assertTrue(prompt.contains("svg-viewer"))
        assertTrue(prompt.contains("oaoVersionCode"))
        assertTrue(LlmPluginAiInspector.SYSTEM_PROMPT.contains("unrelated to novel writing"))
        assertTrue(LlmPluginAiInspector.SYSTEM_PROMPT.contains("compatible=false"))
    }

    @Test
    fun `parseAiResponse handles compatible, incompatible, fenced json, and fails closed`() {
        val ok = LlmPluginAiInspector.parseAiResponse(
            """```json
            {"compatible": true, "summary": "Standalone graph canvas.", "reason": ""}
            ```""",
            fallbackSummary = "fallback",
        )
        assertTrue(ok is AiInspectionOutcome.Compatible)
        assertEquals("Standalone graph canvas.", (ok as AiInspectionOutcome.Compatible).summary)

        val bad = LlmPluginAiInspector.parseAiResponse(
            """{"compatible": false, "summary": "Audio DSP tool", "reason": "Requires missing native library"}""",
            fallbackSummary = "fallback",
        )
        assertTrue(bad is AiInspectionOutcome.Incompatible)
        assertEquals("Requires missing native library", (bad as AiInspectionOutcome.Incompatible).reason)

        // Fail closed on empty, malformed, or missing boolean
        assertTrue(LlmPluginAiInspector.parseAiResponse("", "fb") is AiInspectionOutcome.Uncertain)
        assertTrue(LlmPluginAiInspector.parseAiResponse("not json", "fb") is AiInspectionOutcome.Uncertain)
        assertTrue(LlmPluginAiInspector.parseAiResponse("""{"compatible": "maybe"}""", "fb") is AiInspectionOutcome.Uncertain)
    }

    @Test
    fun `plugin ui files follow safe picker, theme, and dialog rules`() {
        val settingsSrc = ProductionSources.read("ui/plugins/PluginsSettingsScreen.kt")
        val dialogSrc = ProductionSources.read("ui/plugins/PluginCheckResultDialog.kt")
        val moreSrc = ProductionSources.read("ui/plugins/MoreToolsPluginSection.kt")

        // Safe picker guard
        assertTrue(settingsSrc.contains("importLauncher.safeLaunchPicker("))
        assertFalse(settingsSrc.contains("importLauncher.launch("))

        // No hardcoded community market URL
        assertTrue(settingsSrc.contains("marketCommunityUrl: String? = null"))
        assertTrue(settingsSrc.contains("R.string.plugins_market_tbd_hint"))

        // No system dark theme check or banned iOS blues
        for (src in listOf(settingsSrc, dialogSrc, moreSrc)) {
            assertFalse(src.contains("isSystemInDarkTheme("))
            assertFalse(Regex("""Color\(0x[Ff]{2}(007AFF|0A84FF|3478F6|2196F3|1976D2)\)""").containsMatchIn(src))
        }

        // Dialog shows bottom install area ONLY when available
        assertTrue(dialogSrc.contains("if (model.isAvailable && model.installQuestion != null"))
        assertTrue(dialogSrc.contains("Icons.Default.Close"))

        // Sandboxed plugin WebView hardening guards
        assertTrue(moreSrc.contains("override fun onRenderProcessGone"))
        assertTrue(moreSrc.contains("WebViewRenderProcess.handle("))
        assertTrue(moreSrc.contains("object : WebChromeClient()"))
        assertTrue(moreSrc.contains("override fun onPermissionRequest("))
        assertTrue(moreSrc.contains("override fun onJsAlert("))
        assertTrue(moreSrc.contains("blockNetworkLoads = false"))
        assertTrue(moreSrc.contains("Content-Security-Policy"))

        // Coroutine cancellation must not be swallowed as Uncertain
        val inspectorSrc = ProductionSources.read("plugin/LlmPluginAiInspector.kt")
        val checkerSrc = ProductionSources.read("plugin/PluginCompatibilityChecker.kt")
        assertTrue(inspectorSrc.contains("catch (e: kotlinx.coroutines.CancellationException)"))
        assertTrue(checkerSrc.contains("catch (e: kotlinx.coroutines.CancellationException)"))
    }
}
