package com.ai.assistance.quro.providers

import com.ai.assistance.quro.ProductionSources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * [T-documents-provider] The provider class and its manifest registration must
 * stay in sync.
 *
 * `MinisDocumentsProvider` shipped complete (roots, CRUD, mime mapping) but was
 * never declared in `AndroidManifest.xml` — the class doc even said "not yet
 * wired" while noting the authority as upstream's `com.openminis.minis.documents`.
 * Nothing failed: the class compiled, every test passed, and the feature simply
 * did not exist at runtime, because a DocumentsProvider is only discoverable
 * through its manifest entry.
 *
 * A second hazard lived in the same spot: an authority is unique per device, so
 * a hardcoded upstream name would collide with a device running the original
 * Minis app. Both ends are pinned here — manifest presence, and manifest
 * `${applicationId}.documents` == the constant the code uses.
 */
class MinisDocumentsProviderRegistrationTest {

    private val manifest: File = File(ProductionSources.moduleDir, "src/main/AndroidManifest.xml")

    private val applicationId = "com.ai.assistance.quro"

    private fun providerBlock(): String {
        val xml = manifest.readText()
        val start = xml.indexOf(".providers.MinisDocumentsProvider")
        assertTrue("MinisDocumentsProvider is not registered in AndroidManifest.xml", start >= 0)
        val open = xml.lastIndexOf("<provider", start)
        val close = xml.indexOf("</provider>", start)
        assertTrue("provider declaration block is incomplete", open >= 0 && close > start)
        return xml.substring(open, close)
    }

    @Test
    fun `provider 声明带 documents intent-filter 且 exported`() {
        val block = providerBlock()
        assertTrue("missing DOCUMENTS_PROVIDER intent-filter", block.contains("android.content.action.DOCUMENTS_PROVIDER"))
        assertTrue("DocumentsProvider must be exported to be visible to the system Files app", block.contains("""android:exported="true""""))
        assertTrue("MANAGE_DOCUMENTS permission is required", block.contains("android.permission.MANAGE_DOCUMENTS"))
    }

    @Test
    fun `manifest authority 与代码常量一致`() {
        val declared = Regex("""android:authorities="([^"]+)"""").find(providerBlock())
            ?: error("provider declares no android:authorities")
        val resolved = declared.groupValues[1].replace("\${applicationId}", applicationId)
        assertEquals(
            "manifest authority must equal MinisDocumentsProvider.AUTHORITY",
            MinisDocumentsProvider.AUTHORITY,
            resolved,
        )
    }

    @Test
    fun `authority 不得沿用上游包名以免装机冲突`() {
        assertTrue(
            "authority must be scoped to this applicationId",
            MinisDocumentsProvider.AUTHORITY.startsWith(applicationId),
        )
    }
}
