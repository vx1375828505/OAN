package com.ai.assistance.quro.config

import com.ai.assistance.quro.config.audit.ConfigAuditActor
import com.ai.assistance.quro.config.audit.ConfigAuditEntry
import com.ai.assistance.quro.config.audit.ConfigAuditLog
import com.ai.assistance.quro.config.audit.ConfigAuditStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Runtime check that a fictional credential written through the same masking
 * the audit log uses does not come back out of the database.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ConfigAuditRedactionRuntimeTest {

    @Test
    fun `a fictional api key and header token are absent from the stored audit row`() {
        val secret = "fictional-test-key-not-a-real-credential"
        val header = "fictional-header-token-not-a-real-credential"
        val raw = ConfigValue.Obj(
            linkedMapOf(
                "apiKey" to ConfigValue.Str(secret),
                "headers" to ConfigValue.Obj(mapOf("Authorization" to ConfigValue.Str(header))),
                "url" to ConfigValue.Str("https://example.invalid/mcp"),
            ),
        )
        val masked = raw.redactingSecrets().jsonString()
        assertFalse(masked.contains(secret))
        assertFalse(masked.contains(header))
        // Android org.json escapes '/' as '\/', so compare the decoded value.
        val decoded = ConfigValue.decode(masked) as? ConfigValue.Obj
            ?: error("masked audit JSON did not decode: $masked")
        assertEquals(ConfigValue.Str("https://example.invalid/mcp"), decoded.value["url"])
        assertEquals(ConfigValue.Str("••• (hidden)"), decoded.value["apiKey"])

        val log = ConfigAuditLog.init(RuntimeEnvironment.getApplication())
        val id = "audit-redaction-runtime"
        log.append(
            ConfigAuditEntry(
                id = id,
                at = 1L,
                actor = ConfigAuditActor.AGENT,
                sessionId = "main-test",
                scope = "providers",
                key = "providers.demo.apiKey",
                oldValueJSON = ConfigValue.Null.jsonString(),
                newValueJSON = masked,
                confirmedAt = null,
                status = ConfigAuditStatus.REJECTED,
                revertOf = null,
                caption = null,
            ),
        )
        val stored = log.get(id) ?: error("audit row was not stored")
        assertFalse(stored.newValueJSON.contains(secret))
        assertFalse(stored.newValueJSON.contains(header))
        assertTrue(stored.newValueJSON.contains("hidden"))
    }
}
