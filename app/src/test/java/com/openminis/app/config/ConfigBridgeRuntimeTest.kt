package com.ai.assistance.quro.config

import android.os.Looper
import com.ai.assistance.quro.config.audit.ConfigAuditLog
import com.ai.assistance.quro.config.audit.ConfigAuditStatus
import com.ai.assistance.quro.config.collections.McpCollection
import com.ai.assistance.quro.config.confirm.ConfigConfirmationGate
import com.ai.assistance.quro.data.db.AppDatabase
import com.ai.assistance.quro.data.repository.ChatRepository
import com.ai.assistance.quro.data.repository.EnvVarRepository
import com.ai.assistance.quro.data.repository.MCPRepository
import com.ai.assistance.quro.data.repository.ProviderRepository
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicReference

/**
 * Drives apply, cancel, reject, timeout, remove and revert through
 * [ConfigBridge.writeFields] and [ConfigBridge.auditRevert]. Credentials in
 * this test are fictional and must not appear in the audit log or the CLI
 * response.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ConfigBridgeRuntimeTest {

    private val secret = "fictional-mcp-header-not-a-real-credential"
    private val fixtureId = "runtime-mcp-fixture"
    private lateinit var mcpRepo: MCPRepository

    @Before
    fun setUp() {
        val app = RuntimeEnvironment.getApplication()
        MinisConfigPermissionStore.init(app)
        MinisConfigPermissionStore.setEnabled(true)
        ConfigAuditLog.init(app)
        val registry = runCatching { ConfigRegistry.get() }.getOrElse {
            ConfigRegistry.init(
                app,
                ProviderRepository(app),
                EnvVarRepository(app),
                ChatRepository(AppDatabase.getInstance(app).chatDao()),
            )
        }
        // ConfigRegistry and the MCP collection survive across Robolectric
        // test methods, but each method gets a new Application and filesDir.
        // Rebind the collection to this method's store before the bridge writes.
        mcpRepo = MCPRepository(app)
        registry.register(McpCollection(mcpRepo))
        registry.register(McpCollection.summaryField(mcpRepo))
        drainGate()
        ConfigConfirmationGate.timeoutMsForTest = null
    }

    @After
    fun tearDown() {
        runCatching { mcpRepo.delete(fixtureId) }
        ConfigConfirmationGate.timeoutMsForTest = null
        ConfigConfirmationGate.pending.value?.let { ConfigConfirmationGate.userReject() }
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun `apply writes the confirmed theme and cancel leaves it`() {
        val before = theme()
        val target = if (before == "dark") "light" else "dark"

        val cancelled = decide(themeWrite(target), Decision.CANCEL)
        assertEquals("user_rejected", cancelled.getString("error"))
        assertEquals(before, theme())

        val applied = decide(themeWrite(target), Decision.APPLY)
        assertTrue(applied.toString(), applied.optBoolean("ok"))
        assertEquals(target, theme())
        decide(themeWrite(before), Decision.APPLY)
    }

    @Test
    fun `rejecting every row writes nothing`() {
        val before = theme()
        val target = if (before == "dark") "light" else "dark"
        val rejected = decide(themeWrite(target), Decision.REJECT_ROWS)
        assertEquals("all_rejected", rejected.getString("error"))
        assertEquals(before, theme())
    }

    @Test
    fun `an unanswered confirmation times out and writes nothing`() {
        val before = theme()
        val target = if (before == "dark") "light" else "dark"
        ConfigConfirmationGate.timeoutMsForTest = 250L
        val timed = decide(themeWrite(target), Decision.WAIT)
        assertEquals("timeout", timed.getString("error"))
        assertEquals(before, theme())
        val row = ConfigAuditLog.get().recent(20).first { it.key == "appearance.theme" }
        assertEquals(ConfigAuditStatus.TIMEOUT, row.status)
    }

    @Test
    fun `removing an MCP server keeps the fictional header out of audit and cannot be reverted`() {
        val payload = JSONObject()
            .put("id", fixtureId)
            .put("url", "https://example.invalid/mcp")
            .put("headers", JSONObject().put("Authorization", secret))
        val encoded = payload.toString()
        assertTrue("payload did not decode: $encoded", ConfigValue.decode(encoded) is ConfigValue.Obj)
        val added = decide(batch("mcp.append", encoded), Decision.APPLY)
        assertTrue("mcp collection missing", ConfigRegistry.get().collection("mcp") != null)
        if (!added.optBoolean("ok")) {
            System.err.println(
                "MCP_ADD_RESPONSE error=${added.optString("error")} failed=${added.optString("failed_path")}",
            )
            org.junit.Assert.fail("MCP add refused")
        }
        assertFalse(added.toString().contains(secret))
        requireStoredHeader("live", mcpRepo.servers.value)
        requireStoredHeader("disk", diskServers())

        val addAudit = added.getJSONArray("audit_ids").getString(0)
        assertAuditClean(addAudit)

        val removed = decide(batch("mcp.remove", JSONObject.quote(fixtureId)), Decision.APPLY)
        assertTrue(removed.toString(), removed.optBoolean("ok"))
        assertFalse(removed.toString().contains(secret))
        assertTrue(mcpRepo.servers.value.none { it.id == fixtureId })
        assertTrue(diskServers().none { it.id == fixtureId })

        val removeAudit = removed.getJSONArray("audit_ids").getString(0)
        assertAuditClean(removeAudit)
        val stored = ConfigAuditLog.get().get(removeAudit) ?: error("remove audit missing")
        assertFalse(stored.oldValueJSON.contains(secret))
        assertFalse(stored.newValueJSON.contains(secret))

        val reverted = ConfigBridge.auditRevert(removeAudit, "agent", "main-runtime", skipConfirmation = true)
        assertEquals("not_revertable", reverted.getString("error"))
        assertTrue(diskServers().none { it.id == fixtureId })
        assertFalse(reverted.toString().contains(secret))
    }

    @Test
    fun `an invalid collection payload fails before confirmation and deletes nothing`() {
        val payload = JSONObject()
            .put("id", fixtureId)
            .put("url", "https://example.invalid/mcp")
            .put("headers", JSONObject().put("Authorization", secret))
        val added = decide(batch("mcp.append", payload.toString()), Decision.APPLY)
        assertTrue(added.toString(), added.optBoolean("ok"))
        requireStoredHeader("live", mcpRepo.servers.value)

        val before = theme()
        val target = if (before == "dark") "light" else "dark"
        val auditBefore = ConfigAuditLog.get().recent(50).map { it.id }.toSet()
        // Delete the existing server, then add an invalid one (no
        // url/command): the batch must be refused BEFORE confirmation,
        // so the irreversible delete never lands.
        val items = JSONArray()
            .put(JSONObject().put("path", "appearance.theme").put("value_json", JSONObject.quote(target)))
            .put(JSONObject().put("path", "mcp.remove").put("value_json", JSONObject.quote(fixtureId)))
            .put(JSONObject().put("path", "mcp.append").put("value_json", JSONObject().put("id", "runtime-mcp-bad").toString()))
        val refused = decide(items, Decision.APPLY)
        assertFalse(refused.toString(), refused.optBoolean("ok"))
        assertEquals("validation_failed", refused.getString("error"))
        assertEquals("mcp.append", refused.getString("failed_path"))
        assertEquals(before, theme())
        assertTrue(mcpRepo.servers.value.any { it.id == fixtureId })
        assertTrue(diskServers().any { it.id == fixtureId })
        assertTrue(diskServers().none { it.id == "runtime-mcp-bad" })
        assertFalse(refused.toString().contains(secret))
        // No confirmation was requested and nothing was audited as applied.
        val fresh = ConfigAuditLog.get().recent(50).filter { it.id !in auditBefore }
        assertTrue(fresh.toString(), fresh.none { it.status == ConfigAuditStatus.APPLIED })
    }

    @Test
    fun `embedded url credentials and malformed header shapes never surface`() {
        // Malformed shape: headers as an array is refused before
        // confirmation, and the fictional secret is not echoed back.
        val malformed = JSONObject()
            .put("id", fixtureId)
            .put("url", "https://example.invalid/mcp")
            .put("headers", JSONArray().put("Authorization: Bearer $secret"))
        val refused = decide(batch("mcp.append", malformed.toString()), Decision.APPLY)
        assertEquals("validation_failed", refused.getString("error"))
        assertFalse(refused.toString().contains(secret))
        assertTrue(mcpRepo.servers.value.none { it.id == fixtureId })

        // Embedded credentials in the url itself are masked in the
        // applied return, the audit row and the summary read, while the
        // non-secret parts stay visible.
        val payload = JSONObject()
            .put("id", fixtureId)
            .put(
                "url",
                "https://user:fictional-url-pass@example.invalid/mcp" +
                    "?token=fictional-query-token&transport=sse",
            )
            .put("note", "token is fictional-note-token here")
        val added = decide(batch("mcp.append", payload.toString()), Decision.APPLY)
        assertTrue(added.toString(), added.optBoolean("ok"))
        assertFalse(added.toString().contains("fictional-url-pass"))
        assertFalse(added.toString().contains("fictional-query-token"))
        assertTrue(added.toString().contains("example.invalid"))
        assertTrue(added.toString().contains("transport=sse"))
        val auditId = added.getJSONArray("audit_ids").getString(0)
        val stored = ConfigAuditLog.get().get(auditId) ?: error("add audit missing")
        assertFalse(stored.newValueJSON.contains("fictional-url-pass"))
        assertFalse(stored.newValueJSON.contains("fictional-query-token"))
        assertFalse(stored.newValueJSON.contains("fictional-note-token"))
        val summary = ConfigBridge.readField("mcp")
        assertFalse(summary.toString().contains("fictional-url-pass"))
        assertFalse(summary.toString().contains("fictional-query-token"))
    }

    @Test
    fun `setting a command on a url server fails before confirmation`() {
        val payload = JSONObject()
            .put("id", fixtureId)
            .put("url", "https://example.invalid/mcp")
        val added = decide(batch("mcp.append", payload.toString()), Decision.APPLY)
        assertTrue(added.toString(), added.optBoolean("ok"))

        val refused = decide(
            batch("mcp.$fixtureId.command", JSONObject.quote("npx fictional-server")),
            Decision.APPLY,
        )
        assertEquals("validation_failed", refused.getString("error"))
        val server = mcpRepo.servers.value.first { it.id == fixtureId }
        assertEquals("https://example.invalid/mcp", server.url)
        assertTrue(server.command.isNullOrEmpty())
    }

    @Test
    fun `an external change during confirmation is not overwritten`() {
        val before = theme()
        val target = if (before == "dark") "light" else "dark"
        val external = listOf("system", "light", "dark").first { it != before && it != target }
        val result = AtomicReference<JSONObject>()
        val worker = Thread {
            result.set(
                ConfigBridge.writeFields(
                    themeWrite(target), "runtime-test", "agent", "main-runtime",
                ),
            )
        }
        worker.start()
        val deadline = System.currentTimeMillis() + 8_000
        var decided = false
        while (worker.isAlive && System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            val pending = ConfigConfirmationGate.pending.value
            if (pending != null && !decided) {
                // Someone else changes the setting while the dialog waits.
                ConfigRegistry.get().resolveField("appearance.theme")
                    ?.write(ConfigValue.Str(external))
                ConfigConfirmationGate.userApprove(pending.items)
                decided = true
            }
            Thread.sleep(20)
        }
        worker.join(2_000)
        val res = result.get() ?: error("write did not finish")
        assertFalse(res.toString(), res.optBoolean("ok"))
        assertTrue(res.toString(), res.optString("reason").contains("changed while confirmation"))
        assertEquals(external, theme())
        decide(themeWrite(before), Decision.APPLY)
    }

    @Test
    fun `a caption carrying a credential is masked in the audit row`() {
        val before = theme()
        val target = if (before == "dark") "light" else "dark"
        val applied = decide(
            themeWrite(target),
            Decision.APPLY,
            caption = "rotate apiKey fictional-caption-secret now",
        )
        assertTrue(applied.toString(), applied.optBoolean("ok"))
        val auditId = applied.getJSONArray("audit_ids").getString(0)
        val row = ConfigAuditLog.get().get(auditId) ?: error("audit row missing")
        assertFalse(row.caption.orEmpty(), row.caption.orEmpty().contains("fictional-caption-secret"))
        assertTrue(row.caption.orEmpty(), row.caption.orEmpty().contains("rotate"))
        val got = ConfigBridge.auditGet(auditId)
        assertFalse(got.toString().contains("fictional-caption-secret"))
        decide(themeWrite(before), Decision.APPLY)
    }

    @Test
    fun `reverting a confirmed theme change restores the previous value`() {
        val before = theme()
        val target = if (before == "dark") "light" else "dark"
        val applied = decide(themeWrite(target), Decision.APPLY)
        assertTrue(applied.toString(), applied.optBoolean("ok"))
        val auditId = applied.getJSONArray("audit_ids").getString(0)

        val pending = AtomicReference<JSONObject>()
        val worker = Thread {
            pending.set(ConfigBridge.auditRevert(auditId, "user", "main-runtime", skipConfirmation = true))
        }
        worker.start()
        worker.join(10_000)
        val reverted = pending.get() ?: error("revert did not finish")
        assertTrue(reverted.toString(), reverted.optBoolean("ok"))
        assertEquals(before, theme())
        assertEquals(ConfigAuditStatus.REVERTED, ConfigAuditLog.get().get(auditId)?.status)
        // The successful undo writes its own audit row, linked back to the
        // entry it reverted, and the response carries the lineage too.
        assertEquals(auditId, reverted.getString("revert_of"))
        val undoAuditId = reverted.getJSONArray("audit_ids").getString(0)
        val undoRow = ConfigAuditLog.get().get(undoAuditId) ?: error("undo audit row missing")
        assertEquals(ConfigAuditStatus.APPLIED, undoRow.status)
        assertEquals(auditId, undoRow.revertOf)
    }

    @Test
    fun `semantic collection payloads are refused before confirmation`() {
        val auditBefore = ConfigAuditLog.get().recent(50).map { it.id }.toSet()
        // Unknown group strategy token: used to apply as the default.
        val badGroup = decide(
            batch(
                "groups.append",
                JSONObject().put("name", "Runtime Typo Group")
                    .put("strategy", "roundRobin").toString(),
            ),
            Decision.APPLY,
        )
        assertFalse(badGroup.toString(), badGroup.optBoolean("ok"))
        assertEquals("validation_failed", badGroup.getString("error"))
        assertEquals("groups.append", badGroup.getString("failed_path"))

        // Provider apiKey referencing a missing env var.
        val badProvider = decide(
            batch(
                "providers.append",
                JSONObject().put("providerType", "openAI")
                    .put("label", "Runtime Missing Env Provider")
                    .put("apiKey", "\$\$RUNTIME_MISSING_ENV_KEY").toString(),
            ),
            Decision.APPLY,
        )
        assertFalse(badProvider.toString(), badProvider.optBoolean("ok"))
        assertEquals("validation_failed", badProvider.getString("error"))
        assertEquals("providers.append", badProvider.getString("failed_path"))
        assertTrue(badProvider.toString().contains("RUNTIME_MISSING_ENV_KEY"))

        // No confirmation was requested and nothing was applied/audited.
        assertNull(ConfigConfirmationGate.pending.value)
        val fresh = ConfigAuditLog.get().recent(50).filter { it.id !in auditBefore }
        assertTrue(fresh.toString(), fresh.none { it.status == ConfigAuditStatus.APPLIED })
    }

    private fun diskServers() = MCPRepository(RuntimeEnvironment.getApplication()).servers.value

    private fun requireStoredHeader(where: String, servers: List<MCPRepository.MCPServerConfig>) {
        val hit = servers.firstOrNull { it.id == fixtureId }
        val matches = hit?.headers?.get("Authorization") == secret
        if (!matches) {
            // Gradle keeps assertion text out of the CI log. Stderr is stored
            // on the test report, and this line names ids only.
            System.err.println(
                "MCP_STORE $where ids=${servers.map { it.id }} present=${hit != null} " +
                    "headerKey=${hit?.headers?.containsKey("Authorization") == true} headerMatches=$matches",
            )
            org.junit.Assert.fail("MCP server missing from $where store")
        }
    }

    private fun theme(): String {
        val read = ConfigRegistry.get().resolveField("appearance.theme")?.read() as? ConfigValue.Str
        return read?.value ?: "system"
    }

    private fun themeWrite(value: String): JSONArray = batch("appearance.theme", JSONObject.quote(value))

    private fun batch(path: String, valueJson: String): JSONArray =
        JSONArray().put(JSONObject().put("path", path).put("value_json", valueJson))

    private enum class Decision { APPLY, CANCEL, REJECT_ROWS, SKIP_FIRST, WAIT }

    private fun decide(
        items: JSONArray,
        decision: Decision,
        caption: String = "runtime-test",
    ): JSONObject {
        val result = AtomicReference<JSONObject>()
        val error = AtomicReference<Throwable>()
        val worker = Thread {
            try {
                result.set(ConfigBridge.writeFields(items, caption, "agent", "main-runtime"))
            } catch (t: Throwable) {
                error.set(t)
            }
        }
        worker.start()
        val deadline = System.currentTimeMillis() + 8_000
        while (worker.isAlive && System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            val pending = ConfigConfirmationGate.pending.value
            if (pending != null && decision != Decision.WAIT) {
                when (decision) {
                    Decision.APPLY -> ConfigConfirmationGate.userApprove(pending.items)
                    Decision.CANCEL -> ConfigConfirmationGate.userReject()
                    Decision.REJECT_ROWS -> ConfigConfirmationGate.userApprove(
                        pending.items.map { it.copy(isApproved = false) },
                    )
                    Decision.SKIP_FIRST -> ConfigConfirmationGate.userApprove(
                        pending.items.mapIndexed { index, item -> item.copy(isApproved = index != 0) },
                    )
                    Decision.WAIT -> Unit
                }
                shadowOf(Looper.getMainLooper()).idle()
            }
            if (decision == Decision.WAIT) {
                // Robolectric pauses the main clock, so the gate's delay only
                // elapses when the looper is advanced.
                shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(300))
            }
            Thread.sleep(20)
        }
        worker.join(2_000)
        error.get()?.let { throw it }
        return result.get() ?: error("write did not finish; pending=${ConfigConfirmationGate.pending.value}")
    }

    private fun drainGate() {
        val deadline = System.currentTimeMillis() + 2_000
        while (ConfigConfirmationGate.pending.value != null && System.currentTimeMillis() < deadline) {
            ConfigConfirmationGate.userReject()
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(20)
        }
    }

    private fun assertAuditClean(id: String) {
        val got = ConfigBridge.auditGet(id)
        assertTrue(got.toString(), got.optBoolean("ok"))
        assertFalse(got.toString().contains(secret))
        assertNull(got.optJSONObject("entry")?.opt("readable"))
    }
}
