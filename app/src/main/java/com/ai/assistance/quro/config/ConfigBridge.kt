package com.ai.assistance.quro.config

import com.ai.assistance.quro.config.audit.ConfigAuditActor
import com.ai.assistance.quro.config.audit.ConfigAuditEntry
import com.ai.assistance.quro.config.audit.ConfigAuditLog
import com.ai.assistance.quro.config.readable.ConfigReadableRenderer
import com.ai.assistance.quro.config.readable.ReadableSummary
import com.ai.assistance.quro.config.readable.RedactedConfigValue
import com.ai.assistance.quro.config.audit.ConfigAuditStatus
import com.ai.assistance.quro.config.confirm.ConfigConfirmationGate
import com.ai.assistance.quro.config.confirm.ConfirmOutcome
import com.ai.assistance.quro.config.confirm.PendingConfigChange
import com.ai.assistance.quro.config.confirm.PendingConfigChangeItem
import com.ai.assistance.quro.config.plan.AtomicConfigApply
import com.ai.assistance.quro.config.plan.ConfigApplyStep
import com.ai.assistance.quro.logging.AppLogger
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID

/**
 * Bridge between the offload handler (Kotlin / shell args / JSON
 * stdout) and the rest of the Config module (registry, gate, audit
 * log). Mirrors iOS `ConfigOffloadBridge.swift`.
 *
 * Returns plain [JSONObject] envelopes so the handler just wraps them
 * in [com.ai.assistance.quro.sandbox.NativeOffloadResult]. The handler
 * thread is on a background pool, so write paths block via runBlocking
 * on the gate suspend — matching the iOS semaphore-on-detached-Task
 * pattern.
 */
object ConfigBridge {
    private const val TAG = "ConfigBridge"
    private const val DEFAULT_PAGE_SIZE = 20
    private const val MAX_PAGE_SIZE = 100

    private val isoFormatter = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
        timeZone = TimeZone.getTimeZone("UTC")
    }

    /** First-line gate — returns true when the master switch is on. */
    fun isEnabled(): Boolean = MinisConfigPermissionStore.isEnabled

    /**
     * [T-android-config-feature-unavailable] Envelope for a field whose feature
     * does not exist on this device / OS version. Deliberately a DISTINCT code
     * from `permission_denied` so the agent knows this isn't something the user
     * can grant or the agent can retry into — the hardware/OS simply lacks it.
     * Mirrors iOS `unavailableErrorEnvelope` (dba46d42).
     */
    fun unavailableErrorEnvelope(path: String, reason: String): JSONObject = JSONObject().apply {
        put("ok", false)
        put("error", "feature_unavailable")
        put("reason", reason)
        put("user_message", "The setting '$path' isn't available on this device: $reason")
    }

    /** Standardised "minis-config disabled" envelope. Includes user_message. */
    fun disabledErrorEnvelope(): JSONObject = JSONObject().apply {
        put("ok", false)
        put("error", "permission_denied")
        put("reason", "minis-config is disabled in Settings → Permissions.")
        put(
            "user_message",
            "I tried to change a setting but minis-config is currently disabled. " +
                "You can enable it at [Settings → Permissions](minis://settings/permissions), " +
                "then ask me again. Or change the setting yourself directly through the relevant Settings screen."
        )
    }

    // -- list-topics / topic-help --

    /**
     * [T-config-path-dotted-id] OpenMinis#390. For a collection topic, how to
     * write a child path — surfaced by `topic-help` next to the field list,
     * whose example paths now carry raw ids. Null for flat topics. Same text
     * as iOS `ConfigOffloadBridge.pathNoteForTopic` (cef38f13b).
     */
    fun pathNoteForTopic(topic: String): String? {
        if (ConfigRegistry.get().collection(topic) == null) return null
        return "Child paths are $topic.<entry_id>.<field>. Use entry_id exactly as `minis-config get $topic` prints it — dots and slashes need no escaping."
    }

    fun allTopics(): JSONArray =
        JSONArray().also { arr -> for (t in ConfigRegistry.get().topics()) arr.put(t) }

    fun fieldsForTopic(topic: String): JSONArray =
        JSONArray().also { arr ->
            for (f in ConfigRegistry.get().fields(topic = topic)) {
                arr.put(JSONObject().apply {
                    put("path", f.path)
                    put("display_name", f.displayName)
                    put("description", f.description)
                    put("schema", f.valueSchema.helpDescription)
                    put("access", f.access.name.lowercase())
                    put("risk", f.risk.name.lowercase())
                    put("revertable", f.revertable)
                })
            }
        }

    // -- read --

    /**
     * Read a single field with optional filter + pagination. Both
     * filter and pagination only apply to JSON arrays; scalar values
     * pass through unchanged. Mirrors the iOS bridge contract exactly.
     */
    fun readField(
        path: String,
        filter: String? = null,
        page: Int = 0,
        pageSize: Int = 0,
    ): JSONObject {
        val base = readFieldRaw(path)
        if (base.optBoolean("ok", false) != true) return base

        val filterText = filter?.trim()?.takeIf { it.isNotEmpty() }
        val terms: List<String> = filterText
            ?.lowercase()
            ?.split(Regex("\\s+"))
            ?.filter { it.isNotEmpty() }
            ?: emptyList()

        val valueJSON = base.optString("value", "null")
        val parsed = ConfigValue.decode(valueJSON) ?: return base

        fun matches(candidate: ConfigValue): Boolean {
            if (terms.isEmpty()) return true
            val hay = candidate.jsonString().lowercase()
            return terms.all { hay.contains(it) }
        }

        val out = JSONObject()
        // Copy base.
        val keys = base.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            out.put(k, base.opt(k))
        }

        if (parsed is ConfigValue.Arr) {
            val totalRaw = parsed.value.size
            val postFilter = if (terms.isEmpty()) parsed.value else parsed.value.filter(::matches)
            val postFilterCount = postFilter.size

            if (terms.isNotEmpty()) {
                out.put("filtered", true)
                out.put("filter", filterText ?: "")
                out.put("total", totalRaw)
                out.put("matched", postFilterCount)
            }

            val wantsPagination = page > 0 || pageSize > 0
            if (wantsPagination) {
                val size = (if (pageSize > 0) pageSize else DEFAULT_PAGE_SIZE).coerceIn(1, MAX_PAGE_SIZE)
                val totalPages = maxOf(1, (postFilterCount + size - 1) / size)
                val requestedPage = if (page > 0) page else 1
                val pageSlice: List<ConfigValue> =
                    if (requestedPage < 1 || requestedPage > totalPages || postFilterCount == 0) {
                        emptyList()
                    } else {
                        val start = (requestedPage - 1) * size
                        val end = minOf(start + size, postFilterCount)
                        postFilter.subList(start, end)
                    }
                out.put("value", ConfigValue.Arr(pageSlice).jsonString())
                val hasNext = requestedPage < totalPages && postFilterCount > 0
                val hasPrev = requestedPage > 1
                out.put("pagination", JSONObject().apply {
                    put("page", requestedPage)
                    put("page_size", size)
                    put("total", postFilterCount)
                    put("total_pages", totalPages)
                    put("has_next", hasNext)
                    put("has_prev", hasPrev)
                })
                out.put(
                    "agent_hint",
                    paginationHint(
                        path = path, filter = filterText,
                        page = requestedPage, pageSize = size,
                        totalPages = totalPages, total = postFilterCount,
                        pageCount = pageSlice.size,
                    )
                )
            } else if (terms.isNotEmpty()) {
                out.put("value", ConfigValue.Arr(postFilter).jsonString())
            }
        } else if (terms.isNotEmpty()) {
            // Scalar value with filter — pass-or-null.
            val kept: ConfigValue = if (matches(parsed)) parsed else ConfigValue.Null
            out.put("value", kept.jsonString())
            out.put("filtered", true)
            out.put("filter", filterText ?: "")
            out.put("total", 1)
            out.put("matched", if (kept === ConfigValue.Null) 0 else 1)
        }

        return out
    }

    private fun readFieldRaw(path: String): JSONObject {
        if (!MinisConfigPermissionStore.isEnabled) return disabledErrorEnvelope()
        val field = ConfigRegistry.get().resolveField(path) ?: return JSONObject().apply {
            put("ok", false)
            put("error", "unknown_path")
            // [T-config-path-dotted-id] Says which part was wrong.
            put("reason", ConfigRegistry.get().explainUnknownPath(path))
        }
        if (field.access == ConfigAccess.HIDDEN) return JSONObject().apply {
            put("ok", false)
            put("error", "permission_denied")
            put("reason", "'$path' is intentionally not exposed to minis-config.")
        }
        // [T-android-config-feature-unavailable] The device/OS lacks the
        // feature entirely — answer precisely instead of reporting a value the
        // user can't act on.
        field.unavailableReason?.let { return unavailableErrorEnvelope(path, it) }
        return try {
            val v = field.read()
            JSONObject().apply {
                put("ok", true)
                put("value", v.jsonString())
                put("schema", field.valueSchema.helpDescription)
                put("display_name", field.displayName)
            }
        } catch (e: ConfigError.PermissionDenied) {
            // [T-minis-config-provider-add] Forward PermissionDenied verbatim
            // — used by fields that are editable but unreadable (notably
            // providers.<id>.apiKey: writes accepted, reads guarded). Without
            // this branch the previous generic catch reported "read_failed"
            // which is misleading and would confuse the agent's retry logic.
            JSONObject().apply {
                put("ok", false)
                put("error", "permission_denied")
                put("reason", e.message ?: "Read access denied.")
            }
        } catch (e: Throwable) {
            JSONObject().apply {
                put("ok", false)
                put("error", "read_failed")
                put("reason", e.message ?: e.toString())
            }
        }
    }

    private fun paginationHint(
        path: String,
        filter: String?,
        page: Int,
        pageSize: Int,
        totalPages: Int,
        total: Int,
        pageCount: Int,
    ): String {
        val filterFragment = if (filter.isNullOrEmpty()) "" else " --filter \"$filter\""
        if (total == 0) {
            return if (!filter.isNullOrEmpty()) {
                "No items match filter '$filter' under '$path'."
            } else {
                "No items under '$path'."
            }
        }
        if (page > totalPages) {
            val pgWord = if (totalPages == 1) "page" else "pages"
            return "Page $page is out of range (only $totalPages $pgWord available). " +
                "Try: minis-config get $path$filterFragment --page $totalPages"
        }
        if (totalPages <= 1) {
            val itemWord = if (total == 1) "item" else "items"
            return "Showing all $total $itemWord (1 page)."
        }
        if (page < totalPages) {
            return "Showing page $page of $totalPages ($pageCount of $total items). " +
                "To get more, use: minis-config get $path$filterFragment --page ${page + 1} --page-size $pageSize"
        }
        return "Showing page $page of $totalPages ($pageCount of $total items). This is the last page."
    }

    // -- write (single or batch) --

    /**
     * Write one or more fields. Each item is a JSON object
     * `{ "path": ..., "value_json": ... }`. Returns the standard
     * envelope including `applied[]`, `audit_ids[]`, `audit_url`,
     * and `user_message`.
     */
    fun writeFields(
        items: JSONArray,
        caption: String?,
        actorRaw: String,
        sessionId: String?,
    ): JSONObject {
        if (!MinisConfigPermissionStore.isEnabled) return disabledErrorEnvelope()
        // Bridge runs on the offload worker thread; the gate itself
        // does its own context switch to Main for the dialog.
        return runBlocking {
            performWriteBatch(
                items = items,
                caption = caption,
                actorRaw = actorRaw,
                sessionId = sessionId,
                skipConfirmation = false,
            )
        }
    }

    /**
     * Internal write path — used by both [writeFields] and the audit-
     * revert flow. `skipConfirmation` is for user-initiated reverts
     * from the in-app Logs UI: the user already confirmed via a local
     * dialog, so the gate would be redundant.
     */
    suspend fun performWriteBatch(
        items: JSONArray,
        caption: String?,
        actorRaw: String,
        sessionId: String?,
        skipConfirmation: Boolean,
    ): JSONObject {
        // 1. Resolve every path; reject the entire batch on any unknown
        //    or hidden path before bothering the user.
        val resolved = ArrayList<Resolved>(items.length())
        val resolvedItems = ArrayList<PendingConfigChangeItem>(items.length())
        // [T-config-readable] One user-facing description per resolved item,
        // index-aligned with `resolved`. Rendered HERE, before the dialog and
        // before any write, so a record about to be removed is still named.
        // Goes to the dialog row and the audit row ONLY — never into the CLI
        // response (applied[], errors, user_message stay as they were).
        val readables = ArrayList<ReadableSummary>(items.length())
        for (i in 0 until items.length()) {
            val raw = items.optJSONObject(i) ?: return JSONObject().apply {
                put("ok", false)
                put("error", "invalid_args")
                put("reason", "Batch item $i is not an object.")
            }
            val rawPath = raw.optString("path", "")
            val valueJSON = raw.optString("value_json", "null")

            val isAppend = rawPath.endsWith(".append")
            val isRemove = !isAppend && rawPath.endsWith(".remove")
            val resolvePath = when {
                isAppend -> rawPath.removeSuffix(".append")
                isRemove -> rawPath.removeSuffix(".remove")
                else -> rawPath
            }

            // Collection-level append/remove: when `<base>.append` or
            // `<base>.remove` addresses a registered ConfigCollection
            // (not a field), route to collection.add() / remove(). The
            // collection owns dedup, validation, and is_custom enforcement.
            if ((isAppend || isRemove) && ConfigRegistry.get().collection(resolvePath) != null) {
                val coll = ConfigRegistry.get().collection(resolvePath)!!
                val parsedValue = ConfigValue.decode(valueJSON) ?: return JSONObject().apply {
                    put("ok", false)
                    put("error", "invalid_value")
                    put("reason", "Value JSON is not parseable for '$rawPath'.")
                }
                if (isAppend && !coll.addable) {
                    return JSONObject().apply {
                        put("ok", false)
                        put("error", "permission_denied")
                        put("reason", "Collection '${coll.basePath}' does not allow .append.")
                    }
                }
                if (isRemove && !coll.removable) {
                    return JSONObject().apply {
                        put("ok", false)
                        put("error", "permission_denied")
                        put("reason", "Collection '${coll.basePath}' does not allow .remove.")
                    }
                }
                // [T-minis-config-provider-add] Redact credential values
                // (apiKey / oauthToken / manualOAuthToken) BEFORE they reach
                // the confirmation sheet or the audit log. The collection's
                // add() still receives the un-redacted `parsedValue` so it
                // can persist the real secret to the encrypted store; only
                // the displayed / audit-logged copy is masked. A `$$ENV`
                // reference passes through (it's a pointer, not the
                // secret). Mirrors iOS ConfigOffloadBridge:435-441.
                val redactedNewValue = if (isAppend) parsedValue.redactingSecrets() else parsedValue
                resolved.add(
                    Resolved(
                        field = null,
                        collection = coll,
                        collectionVerb = if (isAppend) CollectionVerb.APPEND else CollectionVerb.REMOVE,
                        rawPath = rawPath,
                        scope = coll.basePath,
                        oldValue = ConfigValue.Null,
                        newValue = parsedValue,
                        // Audit / display copy is always the redacted form;
                        // the executor still applies `newValue` un-redacted.
                        auditNewValue = redactedNewValue,
                    )
                )
                val readable = if (isAppend) {
                    ConfigReadableRenderer.forCollectionAdd(coll, RedactedConfigValue.payload(parsedValue))
                } else {
                    ConfigReadableRenderer.forCollectionRemove(
                        coll,
                        (parsedValue as? ConfigValue.Str)?.value ?: parsedValue.displayString,
                    )
                }
                readables.add(readable)
                resolvedItems.add(
                    PendingConfigChangeItem(
                        displayName = coll.displayName,
                        path = rawPath,
                        oldDisplay = if (isAppend) "" else parsedValue.displayString,
                        newDisplay = if (isAppend) redactedNewValue.displayString else "",
                        verb = if (isAppend) "add" else "remove",
                        risk = coll.risk,
                        readable = readable,
                    )
                )
                continue
            }

            val field = ConfigRegistry.get().resolveField(resolvePath)
                ?: return JSONObject().apply {
                    put("ok", false)
                    put("error", "unknown_path")
                    // [T-config-path-dotted-id] Says which part was wrong.
                    put("reason", ConfigRegistry.get().explainUnknownPath(resolvePath))
                }

            // [T-android-config-feature-unavailable] Feature-unavailable gate
            // runs BEFORE the access check, before validation, and before the
            // confirmation dialog — never ask the user to approve a change that
            // cannot possibly apply on this device (e.g. the Android 16 Live
            // Updates surface on hardware without it).
            field.unavailableReason?.let { return unavailableErrorEnvelope(rawPath, it) }

            if (field.access != ConfigAccess.READWRITE) {
                val reason = if (field.access == ConfigAccess.HIDDEN) {
                    "'$rawPath' is intentionally not exposed to minis-config."
                } else {
                    "'$rawPath' is read-only."
                }
                return JSONObject().apply {
                    put("ok", false)
                    put("error", "permission_denied")
                    put("reason", reason)
                }
            }

            val parsedValue = ConfigValue.decode(valueJSON) ?: return JSONObject().apply {
                put("ok", false)
                put("error", "invalid_value")
                put("reason", "Value JSON is not parseable for '$rawPath'.")
            }

            var oldReadable = true
            val oldValue: ConfigValue = try {
                field.read()
            } catch (_: Throwable) {
                oldReadable = false
                ConfigValue.Null
            }

            val newValue: ConfigValue
            val displayVerb: String
            val displayPath: String
            val displayOld: String
            val displayNew: String

            when {
                isAppend -> {
                    val arrSchema = field.valueSchema as? ConfigSchema.Array
                        ?: return JSONObject().apply {
                            put("ok", false)
                            put("error", "invalid_value")
                            put("reason", "'.append' is only valid on array-typed fields; '${field.path}' is not an array.")
                        }
                    try {
                        arrSchema.inner.validate(parsedValue)
                    } catch (e: ConfigError) {
                        return JSONObject().apply {
                            put("ok", false)
                            put("error", "validation_failed")
                            put("reason", e.message ?: e.toString())
                        }
                    }
                    val existing = (oldValue as? ConfigValue.Arr)?.value ?: emptyList()
                    newValue = ConfigValue.Arr(existing + parsedValue)
                    displayVerb = "append"
                    displayPath = rawPath
                    displayOld = ""
                    displayNew = parsedValue.displayString
                }
                isRemove -> {
                    if (field.valueSchema !is ConfigSchema.Array) {
                        return JSONObject().apply {
                            put("ok", false)
                            put("error", "invalid_value")
                            put("reason", "'.remove' is only valid on array-typed fields; '${field.path}' is not an array.")
                        }
                    }
                    val existing = (oldValue as? ConfigValue.Arr)?.value ?: emptyList()
                    val filtered = existing.filter { it != parsedValue }
                    if (filtered.size == existing.size) {
                        return JSONObject().apply {
                            put("ok", false)
                            put("error", "not_found")
                            put("reason", "No occurrence of value ${parsedValue.displayString} in '${field.path}'.")
                        }
                    }
                    newValue = ConfigValue.Arr(filtered)
                    displayVerb = "remove"
                    displayPath = rawPath
                    displayOld = parsedValue.displayString
                    displayNew = ""
                }
                else -> {
                    // [FEAT-261021-03] normalize -> schema -> field checks,
                    // all before the confirmation dialog.
                    val normalized = try {
                        field.normalize(parsedValue).also {
                            field.valueSchema.validate(it)
                            field.validate(it)
                        }
                    } catch (e: ConfigError) {
                        return JSONObject().apply {
                            put("ok", false)
                            put("error", "validation_failed")
                            put("reason", e.message ?: e.toString())
                        }
                    }
                    newValue = normalized
                    displayVerb = "set"
                    displayPath = field.path
                    displayOld = oldValue.displayString
                    displayNew = newValue.displayString
                }
            }

            // [T-minis-config-provider-add] Mask credential writes the
            // same way collection-add does: detect by the path's last
            // segment matching ConfigValue.SECRET_KEYS (apiKey /
            // oauthToken / manualOAuthToken). Field still gets the un-
            // redacted newValue (so the writer can persist the real
            // secret); only audit / display copies are masked. `$$ENV`
            // references are preserved by redactingSecrets.
            val isSecretField = field.path.substringAfterLast('.') in ConfigValue.SECRET_KEYS
            val redactedNewValue = if (isSecretField) maskScalarSecret(newValue) else newValue
            resolved.add(
                Resolved(
                    field = field,
                    collection = null,
                    collectionVerb = null,
                    rawPath = field.path,
                    scope = field.scope,
                    oldValue = oldValue,
                    newValue = newValue,
                    auditNewValue = if (isSecretField) redactedNewValue else null,
                    oldReadable = oldReadable,
                )
            )
            // [T-config-readable] Both sides go through RedactedConfigValue —
            // the same masking as the audit copy — so no secret can reach the
            // rendered text.
            val fieldLeaf = field.path.substringAfterLast('.')
            val readable = ConfigReadableRenderer.forFieldWrite(
                field,
                old = RedactedConfigValue.field(fieldLeaf, oldValue),
                new = RedactedConfigValue.field(fieldLeaf, newValue),
            )
            readables.add(readable)
            resolvedItems.add(
                PendingConfigChangeItem(
                    displayName = field.displayName,
                    path = displayPath,
                    oldDisplay = displayOld,
                    newDisplay = if (isSecretField) redactedNewValue.displayString else displayNew,
                    verb = displayVerb,
                    risk = field.risk,
                    readable = readable,
                )
            )
        }

        // 2. Enqueue confirmation. Suspends until user acts or timeout —
        //    or skipped when the caller already collected user consent
        //    (see [skipConfirmation] doc).
        val outcome: ConfirmOutcome = if (skipConfirmation) {
            ConfirmOutcome.Approved(resolvedItems)
        } else {
            val pending = PendingConfigChange(items = resolvedItems, caption = caption)
            ConfigConfirmationGate.requestConfirmation(pending)
        }

        // 3. Map outcome → audit + user_message.
        val actor = ConfigAuditActor.fromRaw(actorRaw)
        val audit = ConfigAuditLog.get()
        return when (outcome) {
            is ConfirmOutcome.TimedOut -> {
                val now = System.currentTimeMillis()
                for ((i, r) in resolved.withIndex()) {
                    audit.append(
                        ConfigAuditEntry(
                            id = UUID.randomUUID().toString(),
                            at = now, actor = actor, sessionId = sessionId,
                            scope = r.scope, key = r.rawPath,
                            oldValueJSON = r.oldValue.redactingSecrets().jsonString(),
                            newValueJSON = (r.auditNewValue ?: r.newValue.redactingSecrets()).jsonString(),
                            confirmedAt = null, status = ConfigAuditStatus.TIMEOUT,
                            revertOf = null, caption = caption,
                            readable = readables.getOrNull(i),
                        )
                    )
                }
                JSONObject().apply {
                    put("ok", false)
                    put("error", "timeout")
                    put("reason", "Confirmation timed out after ${ConfigConfirmationGate.TIMEOUT_MS / 1000}s.")
                    put("user_message", "I waited but you didn't confirm the change. Tap me again if you want me to retry.")
                }
            }
            is ConfirmOutcome.Rejected -> {
                val now = System.currentTimeMillis()
                for ((i, r) in resolved.withIndex()) {
                    audit.append(
                        ConfigAuditEntry(
                            id = UUID.randomUUID().toString(),
                            at = now, actor = actor, sessionId = sessionId,
                            scope = r.scope, key = r.rawPath,
                            oldValueJSON = r.oldValue.redactingSecrets().jsonString(),
                            newValueJSON = (r.auditNewValue ?: r.newValue.redactingSecrets()).jsonString(),
                            confirmedAt = now, status = ConfigAuditStatus.REJECTED,
                            revertOf = null, caption = caption,
                            readable = readables.getOrNull(i),
                        )
                    )
                }
                JSONObject().apply {
                    put("ok", false)
                    put("error", "user_rejected")
                    put("reason", "User cancelled the change.")
                    put("user_message", "Change cancelled.")
                }
            }
            is ConfirmOutcome.Approved -> ConfigWriteWarnings.collect {
                val now = System.currentTimeMillis()
                fun auditApplied(w: LandedWrite): String {
                    val r = resolved[w.index]
                    val auditId = UUID.randomUUID().toString()
                    audit.append(
                        ConfigAuditEntry(
                            id = auditId, at = now, actor = actor, sessionId = sessionId,
                            scope = r.scope, key = r.rawPath,
                            readable = readables.getOrNull(w.index),
                            oldValueJSON = w.oldJSON,
                            newValueJSON = w.newJSON,
                            confirmedAt = now, status = ConfigAuditStatus.APPLIED,
                            revertOf = null, caption = caption,
                        )
                    )
                    return auditId
                }
                // Rows the user un-ticked are audited as rejected and never written.
                val approvedIdx = ArrayList<Int>()
                for ((idx, row) in outcome.items.withIndex()) {
                    if (idx >= resolved.size) continue
                    if (row.isApproved) {
                        approvedIdx.add(idx)
                        continue
                    }
                    val r = resolved[idx]
                    audit.append(
                        ConfigAuditEntry(
                            id = UUID.randomUUID().toString(), at = now, actor = actor, sessionId = sessionId,
                            scope = r.scope, key = r.rawPath,
                            readable = readables.getOrNull(idx),
                            oldValueJSON = r.oldValue.redactingSecrets().jsonString(),
                            newValueJSON = (r.auditNewValue ?: r.newValue.redactingSecrets()).jsonString(),
                            confirmedAt = now, status = ConfigAuditStatus.REJECTED,
                            revertOf = null, caption = caption,
                        )
                    )
                }
                // [T-config-apply-atomic] The approved rows land together or not
                // at all. Each step records its landed write only after the write
                // returned, and hands back how to undo it.
                val landed = ArrayList<LandedWrite>()
                // steps holds only the approved rows, so a skipped leading row
                // makes the steps index differ from the resolved-batch index.
                // undoFailureIndices are steps indices. The resolved index stays
                // on the landed write so the audit row can look up that batch entry.
                val steps = approvedIdx.mapIndexed { stepIndex, idx ->
                    val r = resolved[idx]
                    val undoable = when {
                        r.collection != null && r.collectionVerb == CollectionVerb.REMOVE -> false
                        r.collection != null && r.collectionVerb == CollectionVerb.APPEND -> r.collection.removable
                        r.field != null -> r.oldReadable && r.field.revertable
                        else -> true
                    }
                    ConfigApplyStep(label = r.rawPath, undoable = undoable) {
                        var oldJSON = r.oldValue.jsonString()
                        var newJSON = r.newValue.redactingSecrets().jsonString()
                        var oldDisplay = r.oldValue.displayString
                        var newDisplay = r.newValue.displayString
                        val displayName: String
                        val displayPath: String
                        val undo: () -> Unit
                        if (r.collection != null && r.collectionVerb != null) {
                            undo = when (r.collectionVerb) {
                                CollectionVerb.APPEND -> {
                                    // newValue is the un-redacted payload so the
                                    // collection persists the real credential;
                                    // audit / display rows use the masked copy.
                                    val newId = r.collection.add(r.newValue)
                                    val withId = augmentWithEntryId(r.auditNewValue ?: r.newValue.redactingSecrets(), newId)
                                    newJSON = withId.jsonString()
                                    newDisplay = withId.displayString
                                    val removeAgain: () -> Unit = { r.collection.remove(newId) }
                                    removeAgain
                                }
                                CollectionVerb.REMOVE -> {
                                    val entryId = (r.newValue as? ConfigValue.Str)?.value
                                        ?: throw ConfigError.InvalidValue(
                                            "${r.collection.basePath}.remove expects a string entry id."
                                        )
                                    // Snapshot the entry pre-removal so audit-revert
                                    // can re-add it verbatim.
                                    // Redact before the snapshot reaches the audit row or the
                                    // CLI response. A field the collection refuses
                                    // to read is already stored as null.
                                    val snapshot = snapshotCollectionChild(r.collection, entryId).redactingSecrets()
                                    r.collection.remove(entryId)
                                    oldJSON = snapshot.jsonString()
                                    oldDisplay = snapshot.displayString
                                    newJSON = ConfigValue.Null.jsonString()
                                    newDisplay = ""
                                    val cannotUndo: () -> Unit = {
                                        throw ConfigError.InvalidValue("Removed entry '$entryId' cannot be restored automatically.")
                                    }
                                    cannotUndo
                                }
                            }
                            displayName = r.collection.displayName
                            displayPath = r.rawPath
                        } else if (r.field != null) {
                            r.field.write(r.newValue)
                            displayName = r.field.displayName
                            displayPath = r.field.path
                            // [T-minis-config-provider-add] Credential fields:
                            // the secret never reaches the audit DB or the screen.
                            if (r.auditNewValue != null) {
                                newJSON = r.auditNewValue.jsonString()
                                newDisplay = r.auditNewValue.displayString
                            }
                            val previous = r.oldValue
                            val writeBack: () -> Unit = { r.field.write(previous) }
                            val cannotUndo: () -> Unit = {
                                throw ConfigError.InvalidValue("'${r.field.path}' cannot be restored automatically.")
                            }
                            undo = if (undoable) writeBack else cannotUndo
                        } else {
                            return@ConfigApplyStep {}
                        }
                        landed.add(LandedWrite(idx, stepIndex, displayName, displayPath, oldJSON, newJSON, oldDisplay, newDisplay))
                        undo
                    }
                }
                if (steps.isEmpty()) {
                    JSONObject().apply {
                        put("ok", false)
                        put("error", "all_rejected")
                        put("reason", "User rejected every row.")
                        put("user_message", "No changes applied.")
                    }
                } else {
                    when (val result = AtomicConfigApply.run(steps)) {
                        is AtomicConfigApply.Outcome.Applied -> {
                            val applied = JSONArray()
                            val auditIds = JSONArray()
                            for (w in landed) {
                                auditIds.put(auditApplied(w))
                                applied.put(JSONObject().apply {
                                    put("path", w.displayPath)
                                    put("display_name", w.displayName)
                                    put("old", w.oldDisplay)
                                    put("new", w.newDisplay)
                                })
                            }
                            JSONObject().apply {
                                put("ok", true)
                                put("applied", applied)
                                put("audit_ids", auditIds)
                                put("audit_url", "minis://settings/logs?tab=config-audit")
                                put("user_message", "Settings updated. Review or revert at [Logs → Config Changes](minis://settings/logs?tab=config-audit).")
                            }
                        }
                        is AtomicConfigApply.Outcome.RolledBack -> {
                            AppLogger.warning(
                                TAG,
                                "write failed for ${result.failedLabel}: ${result.cause.message}; " +
                                    "undone=${result.undone} stuck=${result.undoFailures}",
                            )
                            // Writes that could not be undone are still in effect:
                            // audit them as applied so Logs shows what changed.
                            for (w in landed) {
                                if (w.stepIndex in result.undoFailureIndices) auditApplied(w)
                            }
                            rolledBackEnvelope(result)
                        }
                    }
                }
            }.let { (response, warnings) ->
                // [T-envvar-disable] Non-fatal notes raised during the writes.
                if (warnings.isNotEmpty()) response.put("warnings", JSONArray(warnings))
                response
            }
        }
    }

    /**
     * One resolved entry in a write batch. Either a field op (when
     * [field] is non-null) or a collection-level add/remove (when
     * [collection] + [collectionVerb] are set). Collection ops carry
     * their own [rawPath] (e.g. "models.append") and [scope] (the
     * collection basePath, e.g. "models") because there is no
     * ConfigField to source them from.
     */
    private data class Resolved(
        val field: ConfigField?,
        val collection: ConfigCollection?,
        val collectionVerb: CollectionVerb?,
        val rawPath: String,
        val scope: String,
        val oldValue: ConfigValue,
        val newValue: ConfigValue,
        // [T-minis-config-provider-add] When non-null, audit / display
        // logging uses this instead of `newValue` — the executor still
        // applies `newValue` un-redacted so the credential reaches the
        // collection's add(). null = no redaction needed (use newValue
        // for both surfaces).
        val auditNewValue: ConfigValue? = null,
        // [T-config-apply-atomic] False when the field refused to report its
        // current value (write-only credentials): writing `oldValue` back
        // would not restore it, so the write cannot be undone in a rollback.
        val oldReadable: Boolean = true,
    )

    private enum class CollectionVerb { APPEND, REMOVE }

    /** [T-config-apply-atomic] What one landed write reports to the audit log and the CLI. */
    private data class LandedWrite(
        val index: Int,
        val stepIndex: Int,
        val displayName: String,
        val displayPath: String,
        val oldJSON: String,
        val newJSON: String,
        val oldDisplay: String,
        val newDisplay: String,
    )

    /** [T-config-apply-atomic] Envelope for a confirmed set that failed and was rolled back. */
    private fun rolledBackEnvelope(result: AtomicConfigApply.Outcome.RolledBack): JSONObject {
        val cause = result.cause
        val code = when (cause) {
            is ConfigError.AlreadyExists -> "already_exists"
            is ConfigError.PermissionDenied -> "permission_denied"
            is ConfigError -> "invalid_value"
            else -> "write_failed"
        }
        val why = cause.message ?: cause.javaClass.simpleName
        return JSONObject().apply {
            put("ok", false)
            put("error", code)
            put("failed_path", result.failedLabel)
            put("rolled_back", result.rollbackComplete)
            if (result.rollbackComplete) {
                put(
                    "reason",
                    "Writing '${result.failedLabel}' failed: $why. The ${result.undone} change(s) already written in this " +
                        "confirmed set were rolled back, so nothing was saved.",
                )
                put("user_message", "The change could not be saved and nothing was changed: $why")
            } else {
                val stuck = JSONArray()
                result.undoFailures.forEach { stuck.put(it) }
                put("still_changed", stuck)
                put(
                    "reason",
                    "Writing '${result.failedLabel}' failed: $why. Rollback was incomplete; these are still changed: " +
                        result.undoFailures.joinToString(", ") + ".",
                )
                put(
                    "user_message",
                    "The change failed part-way and could not be fully undone. Still changed: " +
                        result.undoFailures.joinToString(", ") +
                        ". Review them in [Logs → Config Changes](minis://settings/logs?tab=config-audit).",
                )
            }
        }
    }

    /**
     * Mask a scalar credential write. Mirrors the per-key logic in
     * [ConfigValue.redactingSecrets] but for the case where the secret
     * IS the whole value (e.g. `providers.<id>.apiKey = "sk-…"`),
     * which the object-walking redactor wouldn't touch. `$$ENV`
     * references pass through (they're a pointer, not the secret);
     * empty strings pass through (used to clear the credential).
     * Non-string values are returned untouched (shouldn't happen for
     * credential fields, but defensive).
     */
    private fun maskScalarSecret(v: ConfigValue): ConfigValue {
        if (v !is ConfigValue.Str) return v
        if (v.value.startsWith("\$\$")) return v
        if (v.value.isEmpty()) return v
        return ConfigValue.Str("••• (hidden)")
    }

    /**
     * Splice the just-created entry id into the audit payload so the
     * revert path can locate the new row without re-reading repository
     * state (which may have churned by the time the user reverts).
     */
    private fun augmentWithEntryId(payload: ConfigValue, entryId: String): ConfigValue {
        val baseMap = (payload as? ConfigValue.Obj)?.value?.toMutableMap()
            ?: LinkedHashMap()
        baseMap["entry_id"] = ConfigValue.Str(entryId)
        return ConfigValue.Obj(baseMap)
    }

    /**
     * Build a JSON snapshot of a collection child by walking its
     * exposed fields. Used by the .remove path so audit-revert can
     * reconstruct the original entry. Only includes scalar / array
     * fields the collection actually surfaces. The caller redacts the
     * result before it is stored or returned. Collections whose exposed
     * fields cannot rebuild the entry (MCP headers and env, proxy
     * passwords, environment values) are not restored from this snapshot.
     */
    private fun snapshotCollectionChild(coll: ConfigCollection, childId: String): ConfigValue {
        val out = LinkedHashMap<String, ConfigValue>()
        out["entry_id"] = ConfigValue.Str(childId)
        for (field in coll.fields(forId = childId)) {
            val leaf = field.path.substringAfterLast('.', missingDelimiterValue = field.path)
            val v = try { field.read() } catch (_: Throwable) { ConfigValue.Null }
            out[leaf] = v
        }
        return ConfigValue.Obj(out)
    }

    /**
     * Replay payload for reverting a collection remove. Only models can be
     * rebuilt from the fields the snapshot is allowed to keep. Every other
     * collection either holds a secret the snapshot must not store, or its
     * add() needs fields the snapshot does not contain. Returning null means
     * the delete stays deleted.
     */
    private fun removeRevertPayload(basePath: String, oldVal: Map<String, ConfigValue>): ConfigValue.Obj? {
        if (basePath != "models") return null
        val replay = LinkedHashMap<String, ConfigValue>()
        oldVal["providerInstanceId"]?.let { replay["instance_id"] = it }
        oldVal["modelId"]?.let { replay["model_id"] = it }
        oldVal["displayName"]?.let { replay["display_name"] = it }
        if (replay["instance_id"] !is ConfigValue.Str || replay["model_id"] !is ConfigValue.Str) return null
        return ConfigValue.Obj(replay)
    }

    // -- audit --

    fun auditList(limit: Int, scope: String?): JSONObject {
        if (!MinisConfigPermissionStore.isEnabled) return disabledErrorEnvelope()
        val entries = ConfigAuditLog.get().recent(limit, scope)
        val usage = ConfigAuditLog.get().usage()
        return JSONObject().apply {
            put("ok", true)
            put("count", entries.size)
            put("capacity", usage.capacity)
            put("total_used", usage.count)
            put("entries", JSONArray().also { arr -> for (e in entries) arr.put(auditEntryDict(e)) })
        }
    }

    fun auditGet(id: String): JSONObject {
        if (!MinisConfigPermissionStore.isEnabled) return disabledErrorEnvelope()
        val e = ConfigAuditLog.get().get(id) ?: return JSONObject().apply {
            put("ok", false)
            put("error", "not_found")
            put("reason", "No audit entry with id '$id'.")
        }
        return JSONObject().apply {
            put("ok", true)
            put("entry", auditEntryDict(e))
        }
    }

    /**
     * The CLI / agent view of an audit row — an explicit allow-list.
     *
     * [T-config-readable] `e.readable` (the human-readable description) is
     * deliberately NOT emitted: it is for the user only (confirmation dialog
     * + Logs → Config Changes) and must never reach the model. Keep this a
     * field-by-field list; never serialize the whole entry. Guarded by
     * ConfigReadableLeakTest.
     */
    private fun auditEntryDict(e: ConfigAuditEntry): JSONObject = JSONObject().apply {
        put("id", e.id)
        put("at", isoFormatter.format(Date(e.at)))
        put("actor", e.actor.raw)
        put("scope", e.scope)
        put("key", e.key)
        put("old", e.oldValueJSON)
        put("new", e.newValueJSON)
        put("status", e.status.raw)
        if (e.sessionId != null) put("session_id", e.sessionId)
        if (e.confirmedAt != null) put("confirmed_at", isoFormatter.format(Date(e.confirmedAt)))
        if (e.revertOf != null) put("revert_of", e.revertOf)
        if (!e.caption.isNullOrEmpty()) put("caption", e.caption)
    }

    /**
     * Revert a previous applied entry. Builds a synthetic write
     * operation that flips old↔new and routes through the same
     * confirmation path so the user sees what's about to roll back.
     *
     * `skipConfirmation` is for user-initiated reverts from the
     * in-app Logs UI — the user already confirmed via a local dialog,
     * and stacking a second dialog over the Logs sheet would queue
     * silently behind it.
     */
    fun auditRevert(
        id: String,
        actorRaw: String,
        sessionId: String?,
        skipConfirmation: Boolean,
    ): JSONObject {
        if (!MinisConfigPermissionStore.isEnabled) return disabledErrorEnvelope()
        val entry = ConfigAuditLog.get().get(id) ?: return JSONObject().apply {
            put("ok", false)
            put("error", "not_found")
            put("reason", "No audit entry with id '$id'.")
        }
        if (entry.status != ConfigAuditStatus.APPLIED) return JSONObject().apply {
            put("ok", false)
            put("error", "not_revertable")
            put("reason", "Entry is ${entry.status.raw}; only applied entries can be reverted.")
        }

        // Collection ops: rebuild the inverse write. .append → .remove
        // by the recorded entry_id; .remove → .append with the saved
        // snapshot payload (sans entry_id, which the collection will
        // mint fresh — chats hooked to the old id will not auto-rebind).
        val items: JSONArray = if (entry.key.endsWith(".append") || entry.key.endsWith(".remove")) {
            val basePath = entry.key.substringBeforeLast('.')
            val coll = ConfigRegistry.get().collection(basePath)
                ?: return JSONObject().apply {
                    put("ok", false)
                    put("error", "not_revertable")
                    put("reason", "Collection '$basePath' no longer registered.")
                }
            if (entry.key.endsWith(".append")) {
                // Inverse of append = remove. Pull entry_id out of the
                // recorded new value.
                val newVal = ConfigValue.decode(entry.newValueJSON) as? ConfigValue.Obj
                val entryId = (newVal?.value?.get("entry_id") as? ConfigValue.Str)?.value
                    ?: return JSONObject().apply {
                        put("ok", false)
                        put("error", "not_revertable")
                        put("reason", "Audit entry missing entry_id; cannot reverse the add.")
                    }
                JSONArray().put(JSONObject().apply {
                    put("path", "${coll.basePath}.remove")
                    put("value_json", ConfigValue.Str(entryId).jsonString())
                })
            } else {
                // Inverse of remove = append, and only when the snapshot
                // can rebuild the entry without a secret. MCP, proxies,
                // env vars and the other collections cannot: their
                // credentials or hidden values were never stored, so a
                // replay would recreate a stripped entry and look restored.
                val oldVal = (ConfigValue.decode(entry.oldValueJSON) as? ConfigValue.Obj)?.value
                    ?: return JSONObject().apply {
                        put("ok", false)
                        put("error", "not_revertable")
                        put("reason", "Audit entry missing old-value snapshot; cannot reverse the remove.")
                    }
                val replay = removeRevertPayload(coll.basePath, oldVal)
                    ?: return JSONObject().apply {
                        put("ok", false)
                        put("error", "not_revertable")
                        put(
                            "reason",
                            "Removing '${coll.basePath}' cannot be undone from the audit log. " +
                                "The snapshot keeps no credential and cannot rebuild the entry. Add it again if you still need it.",
                        )
                    }
                JSONArray().put(JSONObject().apply {
                    put("path", "${coll.basePath}.append")
                    put("value_json", replay.jsonString())
                })
            }
        } else {
            val field = ConfigRegistry.get().resolveField(entry.key)
            if (field == null || !field.revertable) return JSONObject().apply {
                put("ok", false)
                put("error", "not_revertable")
                put("reason", "Field '${entry.key}' no longer registered, or doesn't support revert.")
            }
            JSONArray().put(JSONObject().apply {
                put("path", entry.key)
                put("value_json", entry.oldValueJSON)
            })
        }
        val res = runBlocking {
            performWriteBatch(
                items = items,
                caption = "minis-config audit revert ${entry.id.take(8)}",
                actorRaw = actorRaw,
                sessionId = sessionId,
                skipConfirmation = skipConfirmation,
            )
        }
        if (res.optBoolean("ok", false)) {
            ConfigAuditLog.get().markReverted(entry.id)
        }
        return res
    }
}
