package com.ai.assistance.quro.config.plan

import com.ai.assistance.quro.ProductionSources
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [T-config-child-no-write] [T-config-apply-atomic] Source guards on the two
 * places the confirmed-write path is wired: the CLI handler refuses child
 * sessions before anything is queued, and the bridge applies the approved
 * rows through the all-or-nothing runner instead of swallowing failures.
 */
class ConfigWriteGuardSourceTest {

    private val handler = ProductionSources.read("sandbox/offload/ConfigOffloadHandler.kt")
    private val bridge = ProductionSources.read("config/ConfigBridge.kt")

    @Test
    fun `every write subcommand is gated on the sandbox session, not the --session flag`() {
        assertTrue(handler.contains("""val WRITE_SUBCOMMANDS = setOf("set", "add", "set-batch", "audit-revert")"""))
        assertTrue(handler.contains("OffloadSessionBinder.resolve(request.peerPid)"))
        assertTrue(handler.contains("ConfigWriteAuthority.denialFor("))
        assertTrue(handler.contains("put(\"reason\", reason)"))
        assertFalse("write gate must not trust the guest env session id", handler.contains("denialFor(request.sessionId"))
        val gate = handler.indexOf("if (sub in WRITE_SUBCOMMANDS)")
        val dispatch = handler.indexOf("\"set\" -> cmdSet(args)")
        assertTrue("gate must run before dispatch", gate in 0 until dispatch)
    }

    @Test
    fun `approved rows are applied through the atomic runner`() {
        val approved = bridge.substring(
            bridge.indexOf("is ConfirmOutcome.Approved ->"),
            bridge.indexOf("}.let { (response, warnings) ->"),
        )
        assertTrue(approved.contains("AtomicConfigApply.run(steps)"))
        assertTrue(approved.contains("rolledBackEnvelope(result)"))
        assertFalse("failures must not be swallowed per row", approved.contains("catch (e: Throwable)"))
        assertFalse(approved.contains("earlyError"))
    }

    @Test
    fun `cancel and timeout audit rows mask secrets`() {
        assertTrue(bridge.contains("r.newValue.redactingSecrets()"))
        assertFalse(
            "timeout and reject must not persist the raw secret",
            bridge.contains("status = ConfigAuditStatus.TIMEOUT") &&
                bridge.substring(bridge.indexOf("is ConfirmOutcome.TimedOut"), bridge.indexOf("is ConfirmOutcome.Rejected"))
                    .contains("r.newValue.jsonString()"),
        )
    }

    @Test
    fun `a removed entry is redacted before audit and MCP delete is not replayed`() {
        assertTrue(bridge.contains("snapshotCollectionChild(r.collection, r.collectionChildId ?: entryId).redactingSecrets()"))
        assertTrue(bridge.contains("removeRevertPayload(coll.basePath, oldVal)"))
        assertTrue(bridge.contains("Removing '\${coll.basePath}' cannot be undone from the audit log."))
        assertFalse(
            bridge.substring(bridge.indexOf("fun auditRevert(")).contains("oldVal[\"providerInstanceId\"]"),
        )
    }

    @Test
    fun `audit rows for a set are written only after the whole set landed`() {
        val approved = bridge.substring(
            bridge.indexOf("is ConfirmOutcome.Approved ->"),
            bridge.indexOf("}.let { (response, warnings) ->"),
        )
        val run = approved.indexOf("AtomicConfigApply.run(steps)")
        val firstAppliedAudit = approved.indexOf("auditIds.put(auditApplied(w))")
        assertTrue(firstAppliedAudit > run)
    }

    @Test
    fun `rollback audit matches the steps index, not the resolved batch index`() {
        val approved = bridge.substring(
            bridge.indexOf("is ConfirmOutcome.Approved ->"),
            bridge.indexOf("}.let { (response, warnings) ->"),
        )
        assertTrue(approved.contains("approvedIdx.mapIndexed { stepIndex, idx ->"))
        assertTrue(approved.contains("LandedWrite(idx, stepIndex,"))
        assertTrue(approved.contains("w.stepIndex in result.undoFailureIndices"))
        assertFalse(approved.contains("w.index in result.undoFailureIndices"))
    }
}
