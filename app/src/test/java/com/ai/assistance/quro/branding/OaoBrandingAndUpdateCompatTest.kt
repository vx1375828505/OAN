package com.ai.assistance.quro.branding

import com.ai.assistance.quro.ProductionSources
import com.ai.assistance.quro.data.UpdatePolicy
import com.ai.assistance.quro.providers.MinisDocumentsProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * [T-oao-branding] Regression and compatibility guard tests for Task 06:
 * - Self-updater accepts both new `OAO-*` and legacy `OAN-*` / `MinisApp-*` APK names
 * - Release repo points at `vx1375828505/OAO` while keeping `applicationId`, version, signing intact
 * - All 23 locale `strings.xml` files set `app_name` to `OAO`
 * - Core user-facing strings drop `OAN` and `No minis files` without altering internal compat keys/paths
 * - OpenMinis GPL-3.0 attribution, internal authorities, DB/prefs/channel IDs, and pinned fingerprint stay untouched
 */
class OaoBrandingAndUpdateCompatTest {

    private val locales = listOf(
        "values", "values-cs", "values-de", "values-es", "values-fa", "values-fil",
        "values-fr", "values-hr", "values-hu", "values-in", "values-it", "values-ja",
        "values-ko", "values-ms", "values-nl", "values-pl", "values-pt-rBR", "values-ro",
        "values-ru", "values-th", "values-tr", "values-zh", "values-zh-rTW",
    )

    @Test
    fun `update policy accepts new OAO assets alongside legacy OAN and MinisApp names`() {
        assertEquals(
            UpdatePolicy.ApkName("1.22", 44, null),
            UpdatePolicy.parseApkName("OAO-v1.22-build44.apk"),
        )
        assertEquals(
            UpdatePolicy.ApkName("1.22.1", 45, "arm64-v8a"),
            UpdatePolicy.parseApkName("OAO-1.22.1-build45-arm64-v8a.apk"),
        )
        assertEquals(
            UpdatePolicy.ApkName("1.21", 43, null),
            UpdatePolicy.parseApkName("OAN-v1.21-build43.apk"),
        )
        assertEquals(
            UpdatePolicy.ApkName("1.16", 31, "arm64-v8a"),
            UpdatePolicy.parseApkName("MinisApp-1.16-build31-arm64-v8a.apk"),
        )

        val repo = "vx1375828505/OAO"
        assertTrue(UpdatePolicy.isReleaseAssetOf("https://github.com/$repo/releases/download/v1.22/OAO-v1.22-build44.apk", repo))
        assertFalse(UpdatePolicy.isReleaseAssetOf("https://evil.example/$repo/releases/download/v1.22/OAO-v1.22-build44.apk", repo))
        assertFalse(UpdatePolicy.isReleaseAssetOf("https://github.com/vx1375828505/OAN/releases/download/v1.21/OAN-v1.21-build43.apk", repo))
    }

    @Test
    fun `all 23 locale strings set app_name to OAO and core locales drop legacy OAN wording`() {
        val appNameRegex = Regex("""<string\s+name="app_name"[^>]*>([^<]*)</string>""")
        val oanTextRegex = Regex(""">[^<]*\bOAN\b[^<]*<""")
        for (loc in locales) {
            val xml = File(ProductionSources.resDir, "$loc/strings.xml").readText(Charsets.UTF_8)
            val appName = appNameRegex.find(xml)?.groupValues?.get(1)
            assertEquals("$loc app_name must be OAO", "OAO", appName)
            assertFalse("$loc must not expose standalone OAN in string text", oanTextRegex.containsMatchIn(xml))
        }

        val defaultXml = File(ProductionSources.resDir, "values/strings.xml").readText(Charsets.UTF_8)
        assertFalse(defaultXml.contains(">No minis files<"))
        assertTrue(defaultXml.contains(">No OAO files<"))
    }

    @Test
    fun `gradle and workflows update release naming without altering identity or signing`() {
        val appGradle = File(ProductionSources.moduleDir, "build.gradle.kts").readText(Charsets.UTF_8)
        assertTrue(appGradle.contains("applicationId = \"com.ai.assistance.quro\""))
        assertTrue(appGradle.contains("buildConfigField(\"String\", \"RELEASE_REPO\", \"\\\"vx1375828505/OAO\\\"\")"))

        val repoRoot = ProductionSources.moduleDir.parentFile!!
        val settingsGradle = File(repoRoot, "settings.gradle.kts").readText(Charsets.UTF_8)
        assertTrue(settingsGradle.contains("rootProject.name = \"OAO\""))

        val releaseYml = File(repoRoot, ".github/workflows/release.yml").readText(Charsets.UTF_8)
        assertTrue(releaseYml.contains("--title \"OAO \${GITHUB_REF_NAME}\""))
        assertTrue(releaseYml.contains("OAO-\${GITHUB_REF_NAME}-build\${CODE}.apk"))
        assertTrue(releaseYml.contains("scripts/sign.sh"))
        assertTrue(releaseYml.contains("ZORV_KEYSTORE_BASE64"))

        val commonSh = File(repoRoot, "scripts/lib/common.sh").readText(Charsets.UTF_8)
        assertTrue(
            "Pinned signing fingerprint must remain unchanged without explicit owner approval",
            commonSh.contains("38:4C:85:A3:B3:DF:95:38:47:55:F4:59:B5:38:FF:91:52:97:E4:26:4A:79:70:6E:6D:E8:52:C2:C3:D1:E8:4A"),
        )
    }

    @Test
    fun `internal compatibility contracts and GPL attribution remain intact`() {
        assertEquals("com.ai.assistance.quro.documents", MinisDocumentsProvider.AUTHORITY)
        val docProvider = ProductionSources.read("providers/MinisDocumentsProvider.kt")
        assertTrue(docProvider.contains("Root.COLUMN_TITLE, \"OAO\""))
        assertTrue(docProvider.contains("if (documentId.isEmpty()) \"OAO\""))

        val alarmMgr = ProductionSources.read("offload/AlarmOffloadManager.kt")
        assertTrue(alarmMgr.contains("const val CHANNEL_ID = \"minis_alarms\""))
        assertTrue(alarmMgr.contains("private const val PREFS_NAME = \"minis_alarms_prefs\""))
        assertTrue(alarmMgr.contains("\"OAO Alarms & Timers\""))

        val readme = File(ProductionSources.moduleDir.parentFile!!, "README.md").readText(Charsets.UTF_8)
        assertTrue(readme.contains("OpenMinis"))
        assertTrue(readme.contains("GPL"))
    }

    @Test
    fun `settings feedback entry uses OAO repository link instead of legacy email`() {
        val settingsScreen = ProductionSources.read("ui/settings/SettingsScreen.kt")
        assertFalse(settingsScreen.contains("dev@openminis.app"))
        assertFalse(settingsScreen.contains("Minis Feedback"))
        assertTrue(settingsScreen.contains("buildRepoFeedbackUrl()"))
        assertTrue(settingsScreen.contains("https://github.com/\${com.ai.assistance.quro.BuildConfig.RELEASE_REPO}/issues/new"))

        val feedbackItemRegex = Regex("""<string\s+name="settings_feedback_email"[^>]*>([^<]*)</string>""")
        for (loc in locales) {
            val xml = File(ProductionSources.resDir, "$loc/strings.xml").readText(Charsets.UTF_8)
            val label = feedbackItemRegex.find(xml)?.groupValues?.get(1)
            assertTrue("$loc settings_feedback_email must point to GitHub", label != null && label.contains("GitHub"))
        }
    }
}
