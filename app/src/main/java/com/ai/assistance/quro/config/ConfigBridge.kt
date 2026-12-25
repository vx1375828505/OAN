package com.ai.assistance.quro.config

import com.ai.assistance.quro.config.audit.ConfigAuditActor
import com.ai.assistance.quro.config.audit.ConfigAuditEntry
import com.ai.assistance.quro.config.audit.ConfigAuditLog
import com.ai.assistance.quro.config.collections.McpCollection
import com.ai.assistance.quro.config.collections.ModelsCollection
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
import com.ai.assistance.quro.provider.thinking.ThinkingRuleCoding
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Collections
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

    /**
     * Audit ids with a revert currently in flight in this process. The
     * cross-process guard is ConfigAuditLog.claimRevert's conditional
     * UPDATE; this set is the cheap same-process refusal (and the only
     * guard if the claim column could not be added), so a second
     * revert here never even reaches the database claim.
     */
    private val revertClaims: MutableSet<String> =
        Collections.synchronizedSet(mutableSetOf<String>())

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
        revertOf: String? = null,
    ): JSONObject {
        // The caption is caller-supplied free text that reaches the
        // confirmation dialog, the lock-screen notification and the audit
        // log. Mask embedded credentials and cap its length once, here,
        // so every surface downstream only ever sees the safe form.
        val safeCaption = caption?.let { ConfigValue.sanitizeCaption(it) }
            ?.takeIf { it.isNotEmpty() }
        // Batch simulation for pre-validation: child ids / natural keys as
        // they will stand after each row of THIS batch, so duplicate adds,
        // double removes and remove-then-re-add are judged before the
        // confirmation dialog, not discovered mid-apply.
        val plannedChildIds = HashMap<String, MutableSet<String>>()
        val plannedNames = HashMap<String, MutableSet<String>>()
        // Planned mcp url/command per child, for transport exclusivity.
        val plannedTransport = HashMap<String, Pair<String, String>>()
        // Planned child count per collection (count limits) and env var
        // names this batch removes (a provider added later in the batch
        // must not reference a variable that will be gone at apply).
        val plannedChildCounts = HashMap<String, Int>()
        val plannedEnvVarRemoves = HashSet<String>()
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
                // Validate the payload BEFORE the confirmation dialog:
                // unknown keys, wrong types, missing required fields,
                // duplicate ids and url/command exclusivity must fail the
                // whole batch here, so an irreversible remove earlier in
                // the batch can never land before a later row turns out
                // to be invalid.
                val plannedIds = plannedChildIds.getOrPut(coll.basePath) {
                    coll.childIds().toMutableSet()
                }
                val childId = try {
                    if (isAppend) {
                        validateCollectionAppend(
                            coll, parsedValue, plannedIds, plannedNames,
                            plannedChildCounts, plannedEnvVarRemoves,
                        )
                    } else {
                        validateCollectionRemove(
                            coll, parsedValue, plannedIds, plannedNames,
                            plannedChildCounts, plannedEnvVarRemoves,
                        )
                    }
                } catch (e: ConfigError) {
                    return validationEnvelope(rawPath, e)
                }
                // [T-minis-config-provider-add] Redact credential values
                // BEFORE they reach the confirmation sheet or the audit
                // log, whatever shape they arrived in. The collection's
                // add() still receives the un-redacted `parsedValue` so it
                // can persist the real secret to the encrypted store; only
                // the displayed / audit-logged copy is masked. A full valid
                // `$$NAME` reference passes through (it's a pointer, not
                // the secret).
                val redactedNewValue = parsedValue.redactingSecrets()
                // For a remove, snapshot the entry NOW (redacted): the
                // audit row for a timeout/reject shows what would have
                // been removed, and apply re-checks the snapshot so an
                // external change during confirmation is not silently
                // deleted. The snapshot holds no credential (headers/env
                // are not exposed fields), so an MCP remove stays
                // non-rollbackable exactly as before.
                val snapshot = if (isRemove && childId != null) {
                    snapshotCollectionChild(coll, childId).redactingSecrets()
                } else {
                    ConfigValue.Null
                }
                resolved.add(
                    Resolved(
                        field = null,
                        collection = coll,
                        collectionVerb = if (isAppend) CollectionVerb.APPEND else CollectionVerb.REMOVE,
                        rawPath = rawPath,
                        scope = coll.basePath,
                        oldValue = snapshot,
                        newValue = parsedValue,
                        // Audit / display copy is always the redacted form;
                        // the executor still applies `newValue` un-redacted.
                        auditNewValue = redactedNewValue,
                        auditOldValue = snapshot,
                        collectionChildId = childId,
                        childKey = childId?.let { "${coll.basePath}:$it" },
                        group = coll.basePath,
                    )
                )
                val readable = if (isAppend) {
                    ConfigReadableRenderer.forCollectionAdd(coll, RedactedConfigValue.payload(parsedValue))
                } else {
                    ConfigReadableRenderer.forCollectionRemove(
                        coll,
                        ConfigValue.redactSensitiveText(
                            (parsedValue as? ConfigValue.Str)?.value ?: parsedValue.displayString,
                        ),
                    )
                }
                readables.add(readable)
                resolvedItems.add(
                    PendingConfigChangeItem(
                        displayName = coll.displayName,
                        path = rawPath,
                        oldDisplay = if (isAppend) "" else redactedNewValue.displayString,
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
                    displayNew = parsedValue.redactingSecrets().displayString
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
                    displayOld = parsedValue.redactingSecrets().displayString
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
            // segment naming a credential (apiKey, password, authKey, any
            // *Token / *Secret spelling). Field still gets the un-redacted
            // newValue (so the writer can persist the real secret); only
            // audit / display copies are masked, at any value shape. A
            // full valid `$$NAME` reference is preserved; `$$not-a-ref!`
            // is a literal secret and is masked. Non-credential values
            // still get embedded-credential masking (url userinfo/query,
            // command tokens, note text) for display and audit, old and
            // new alike.
            val fieldLeaf = field.path.substringAfterLast('.')
            val isSecretField = ConfigValue.isSensitiveKey(fieldLeaf)
            val auditOldValue = if (isSecretField) maskScalarSecret(oldValue) else oldValue.redactingSecrets()
            val auditNewValue = if (isSecretField) maskScalarSecret(newValue) else newValue.redactingSecrets()
            val split = ConfigRegistry.splitCollectionPath(field.path)
            val childKey = if (split != null &&
                ConfigRegistry.get().collection(split.first) != null
            ) {
                "${split.first}:${split.second}"
            } else {
                null
            }
            // Track the planned MCP transport for this child so a batch
            // that would leave both url and command set fails before the
            // confirmation dialog (the writer enforces it again at apply).
            if (split != null && split.first == "mcp" && displayVerb == "set" &&
                (fieldLeaf == "url" || fieldLeaf == "command")
            ) {
                val key = "mcp:${split.second}"
                val current = plannedTransport.getOrPut(key) {
                    fun sibling(leaf: String): String {
                        if (leaf == fieldLeaf) {
                            return (oldValue as? ConfigValue.Str)?.value.orEmpty()
                        }
                        val f = ConfigRegistry.get()
                            .resolveField("mcp.${split.second}.$leaf") ?: return ""
                        return try {
                            (f.read() as? ConfigValue.Str)?.value.orEmpty()
                        } catch (_: Throwable) {
                            ""
                        }
                    }
                    sibling("url") to sibling("command")
                }
                val text = (newValue as? ConfigValue.Str)?.value.orEmpty()
                plannedTransport[key] = if (fieldLeaf == "url") {
                    text to current.second
                } else {
                    current.first to text
                }
            }
            resolved.add(
                Resolved(
                    field = field,
                    collection = null,
                    collectionVerb = null,
                    rawPath = field.path,
                    scope = field.scope,
                    oldValue = oldValue,
                    newValue = newValue,
                    auditNewValue = auditNewValue,
                    oldReadable = oldReadable,
                    auditOldValue = auditOldValue,
                    childKey = childKey,
                    group = childKey ?: field.path,
                )
            )
            // [T-config-readable] Both sides go through RedactedConfigValue
            // after the same masking as the audit copy, so no secret —
            // including one embedded in a url/command/note — can reach the
            // rendered text.
            val readable = ConfigReadableRenderer.forFieldWrite(
                field,
                old = RedactedConfigValue.field(fieldLeaf, auditOldValue),
                new = RedactedConfigValue.field(fieldLeaf, auditNewValue),
            )
            readables.add(readable)
            resolvedItems.add(
                PendingConfigChangeItem(
                    displayName = field.displayName,
                    path = displayPath,
                    oldDisplay = if (displayVerb == "set") auditOldValue.displayString else displayOld,
                    newDisplay = if (displayVerb == "set") auditNewValue.displayString else displayNew,
                    verb = displayVerb,
                    risk = field.risk,
                    readable = readable,
                )
            )
        }

        // Whole-batch checks that need every row resolved, still before
        // the confirmation dialog: an MCP child left with both transports,
        // and a field write aimed at a child this same batch adds/removes
        // (its captured old value would be stale or ambiguous at apply).
        for ((key, transport) in plannedTransport) {
            if (transport.first.isNotEmpty() && transport.second.isNotEmpty()) {
                return validationEnvelope(
                    key.replace(':', '.'),
                    ConfigError.InvalidValue(
                        "MCP server '${key.removePrefix("mcp:")}' would have both a url and a " +
                            "command; give url or command, not both (clear the other transport " +
                            "in the same batch to switch).",
                    ),
                )
            }
        }
        val collectionChildKeys = resolved
            .filter { it.collection != null }
            .mapNotNull { it.childKey }
            .toSet()
        for (r in resolved) {
            if (r.field != null && r.childKey != null && r.childKey in collectionChildKeys) {
                return validationEnvelope(
                    r.rawPath,
                    ConfigError.InvalidValue(
                        "'${r.rawPath}' writes a field of an entry this same batch adds or " +
                            "removes; split it into a separate change so the entry it applies " +
                            "to is unambiguous.",
                    ),
                )
            }
        }

        // 2. Enqueue confirmation. Suspends until user acts or timeout —
        //    or skipped when the caller already collected user consent
        //    (see [skipConfirmation] doc).
        val outcome: ConfirmOutcome = if (skipConfirmation) {
            ConfirmOutcome.Approved(resolvedItems)
        } else {
            val pending = PendingConfigChange(items = resolvedItems, caption = safeCaption)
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
                            oldValueJSON = r.auditOldValue.jsonString(),
                            newValueJSON = (r.auditNewValue ?: r.newValue.redactingSecrets()).jsonString(),
                            confirmedAt = null, status = ConfigAuditStatus.TIMEOUT,
                            revertOf = revertOf, caption = safeCaption,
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
                            oldValueJSON = r.auditOldValue.jsonString(),
                            newValueJSON = (r.auditNewValue ?: r.newValue.redactingSecrets()).jsonString(),
                            confirmedAt = now, status = ConfigAuditStatus.REJECTED,
                            revertOf = revertOf, caption = safeCaption,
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
                            revertOf = revertOf, caption = safeCaption,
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
                            oldValueJSON = r.auditOldValue.jsonString(),
                            newValueJSON = (r.auditNewValue ?: r.newValue.redactingSecrets()).jsonString(),
                            confirmedAt = now, status = ConfigAuditStatus.REJECTED,
                            revertOf = revertOf, caption = safeCaption,
                        )
                    )
                }
                // [T-config-apply-atomic] The approved rows land together or not
                // at all. Each step records its landed write only after the write
                // returned, and hands back how to undo it. Irreversible steps
                // run last wherever reordering is safe (AtomicConfigApply.order
                // keeps same-group rows in approved order), and a step that
                // fails after partially landing reports the landed part through
                // partialRecovery so it joins the rollback accounting.
                val landed = ArrayList<LandedWrite>()
                // Field values as this batch leaves them, so a second row on
                // the same field is checked against the first row's result,
                // not against the stale pre-confirmation snapshot.
                val expectedFieldValues = HashMap<String, ConfigValue>()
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
                    val displayName = r.collection?.displayName ?: r.field?.displayName ?: r.rawPath
                    val displayPath = r.field?.path ?: r.rawPath
                    fun registerLanded(
                        oldJSON: String,
                        newJSON: String,
                        oldDisplay: String,
                        newDisplay: String,
                    ) {
                        if (landed.none { it.stepIndex == stepIndex }) {
                            landed.add(
                                LandedWrite(idx, stepIndex, displayName, displayPath, oldJSON, newJSON, oldDisplay, newDisplay),
                            )
                        }
                    }
                    // State captured at apply time for partial-write recovery.
                    var beforeChildIds: Set<String>? = null
                    var writeAttempted = false
                    var expectedBeforeWrite: ConfigValue = r.oldValue
                    val partialRecovery: () -> (() -> Unit)? = {
                        val coll = r.collection
                        when {
                            !writeAttempted -> null
                            coll != null && r.collectionVerb == CollectionVerb.APPEND -> {
                                val before = beforeChildIds
                                val newIds = if (before == null) {
                                    emptyList()
                                } else {
                                    coll.childIds().filter { it !in before }
                                }
                                if (newIds.isEmpty()) {
                                    null
                                } else {
                                    val withId = augmentWithEntryId(
                                        r.auditNewValue ?: r.newValue.redactingSecrets(),
                                        newIds.first(),
                                    )
                                    registerLanded(
                                        r.auditOldValue.jsonString(), withId.jsonString(),
                                        r.auditOldValue.displayString, withId.displayString,
                                    )
                                    val undoPartial: () -> Unit = {
                                        if (!coll.removable) {
                                            throw ConfigError.InvalidValue(
                                                "Added entry '${newIds.first()}' cannot be removed automatically.",
                                            )
                                        }
                                        newIds.forEach { coll.remove(it) }
                                    }
                                    undoPartial
                                }
                            }
                            coll != null && r.collectionVerb == CollectionVerb.REMOVE -> {
                                val entryId = r.collectionChildId
                                val before = beforeChildIds
                                if (entryId == null || before == null ||
                                    entryId !in before || entryId in coll.childIds()
                                ) {
                                    null
                                } else {
                                    // The entry is gone even though remove()
                                    // threw: it landed and cannot be undone.
                                    registerLanded(
                                        r.auditOldValue.jsonString(),
                                        ConfigValue.Null.jsonString(),
                                        r.auditOldValue.displayString, "",
                                    )
                                    val cannotUndo: () -> Unit = {
                                        throw ConfigError.InvalidValue(
                                            "Removed entry '$entryId' cannot be restored automatically.",
                                        )
                                    }
                                    cannotUndo
                                }
                            }
                            r.field != null -> {
                                val current = try {
                                    r.field.read()
                                } catch (_: Throwable) {
                                    null
                                }
                                val landedPartially = if (current != null) {
                                    current != expectedBeforeWrite
                                } else {
                                    // Unreadable (write-only credential): the
                                    // write may have landed; report it as
                                    // still changed rather than stay silent.
                                    !r.oldReadable
                                }
                                if (!landedPartially) {
                                    null
                                } else {
                                    val currentAudit = current?.redactingSecrets() ?: r.auditNewValue
                                    registerLanded(
                                        r.auditOldValue.jsonString(),
                                        (currentAudit ?: r.newValue.redactingSecrets()).jsonString(),
                                        r.auditOldValue.displayString,
                                        (currentAudit ?: r.auditNewValue)?.displayString ?: "",
                                    )
                                    val previous = expectedBeforeWrite
                                    val undoPartial: () -> Unit = {
                                        if (!undoable) {
                                            throw ConfigError.InvalidValue(
                                                "'${r.field.path}' cannot be restored automatically.",
                                            )
                                        }
                                        r.field.write(previous)
                                    }
                                    undoPartial
                                }
                            }
                            else -> null
                        }
                    }
                    ConfigApplyStep(
                        label = r.rawPath,
                        undoable = undoable,
                        group = r.group,
                        partialRecovery = partialRecovery,
                    ) {
                        var oldJSON = r.auditOldValue.jsonString()
                        var newJSON = (r.auditNewValue ?: r.newValue.redactingSecrets()).jsonString()
                        var oldDisplay = r.auditOldValue.displayString
                        var newDisplay = (r.auditNewValue ?: r.newValue.redactingSecrets()).displayString
                        val undo: () -> Unit
                        if (r.collection != null && r.collectionVerb != null) {
                            undo = when (r.collectionVerb) {
                                CollectionVerb.APPEND -> {
                                    beforeChildIds = r.collection.childIds().toSet()
                                    val explicitId = r.collectionChildId
                                    if (explicitId != null && explicitId in beforeChildIds!!) {
                                        throw ConfigError.InvalidValue(
                                            "Entry '$explicitId' already exists in " +
                                                "'${r.collection.basePath}' (added while confirmation " +
                                                "was pending?); refusing to overwrite it.",
                                        )
                                    }
                                    // newValue is the un-redacted payload so the
                                    // collection persists the real credential;
                                    // audit / display rows use the masked copy.
                                    writeAttempted = true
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
                                    beforeChildIds = r.collection.childIds().toSet()
                                    if ((r.collectionChildId ?: entryId) !in beforeChildIds!!) {
                                        throw ConfigError.InvalidValue(
                                            "Entry '$entryId' no longer exists in " +
                                                "'${r.collection.basePath}' (removed while " +
                                                "confirmation was pending?).",
                                        )
                                    }
                                    // Re-snapshot and compare with the
                                    // pre-confirmation snapshot: an external
                                    // change during confirmation must not be
                                    // silently deleted. Skipped when this
                                    // batch itself re-added the entry earlier
                                    // (remove, re-add, remove again), where
                                    // the snapshot legitimately differs.
                                    // Redact before the snapshot reaches the
                                    // audit row or the CLI response.
                                    val snapshot = snapshotCollectionChild(r.collection, r.collectionChildId ?: entryId).redactingSecrets()
                                    val reAddedInBatch = approvedIdx
                                        .take(stepIndex)
                                        .any { earlier ->
                                            val e = resolved[earlier]
                                            e.collectionVerb == CollectionVerb.APPEND &&
                                                e.childKey != null && e.childKey == r.childKey
                                        }
                                    if (!reAddedInBatch && snapshot != r.oldValue) {
                                        throw ConfigError.InvalidValue(
                                            "Entry '$entryId' in '${r.collection.basePath}' changed " +
                                                "while confirmation was pending; refusing to remove " +
                                                "the changed entry. Review it and retry.",
                                        )
                                    }
                                    writeAttempted = true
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
                        } else if (r.field != null) {
                            // External change during confirmation: the value
                            // captured before the dialog is stale, and writing
                            // the approved new value (computed from it, for
                            // append/remove) would silently overwrite the
                            // external change. Refuse instead. A second row
                            // on the same field expects the first row's
                            // result. Write-only credentials cannot be
                            // checked this way (old value unreadable).
                            val expected = expectedFieldValues[r.field.path] ?: r.oldValue
                            expectedBeforeWrite = expected
                            if (r.oldReadable) {
                                val current = try {
                                    r.field.read()
                                } catch (_: Throwable) {
                                    null
                                }
                                if (current != null && current != expected) {
                                    throw ConfigError.InvalidValue(
                                        "'${r.field.path}' changed while confirmation was " +
                                            "pending; refusing to overwrite the newer value. " +
                                            "Review it and retry.",
                                    )
                                }
                            }
                            writeAttempted = true
                            r.field.write(r.newValue)
                            // Expect what the field actually holds now
                            // (its stored representation may differ from
                            // the normalized input) for a later row on
                            // the same field.
                            expectedFieldValues[r.field.path] = try {
                                r.field.read()
                            } catch (_: Throwable) {
                                r.newValue
                            }
                            val previous = expected
                            val writeBack: () -> Unit = { r.field.write(previous) }
                            val cannotUndo: () -> Unit = {
                                throw ConfigError.InvalidValue("'${r.field.path}' cannot be restored automatically.")
                            }
                            undo = if (undoable) writeBack else cannotUndo
                        } else {
                            return@ConfigApplyStep {}
                        }
                        registerLanded(oldJSON, newJSON, oldDisplay, newDisplay)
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
                            for (w in landed.sortedBy { it.stepIndex }) {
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
        // Redacted copy of `oldValue` for audit / display, masked exactly
        // like the new value (credential leaf, embedded secrets, snapshot
        // of a removed entry). Applied, timeout and reject rows all use it.
        val auditOldValue: ConfigValue = ConfigValue.Null,
        // Explicit collection child id for append/remove rows, when the
        // payload names one (mcp add, every remove).
        val collectionChildId: String? = null,
        // "basePath:childId" for rows aimed at one collection child; used
        // to refuse field writes to a child the same batch adds/removes.
        val childKey: String? = null,
        // Ordering group for AtomicConfigApply: rows in one group keep
        // approved order; irreversible rows run last across groups.
        val group: String = scope,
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
     * which the object-walking redactor wouldn't touch. Any shape is
     * masked (array/object/number/boolean included); only a full valid
     * `$$NAME` reference and the empty string (clearing the credential)
     * pass through.
     */
    private fun maskScalarSecret(v: ConfigValue): ConfigValue =
        ConfigValue.maskSecretValue(v)

    /** Envelope for a batch refused by pre-confirmation validation. */
    private fun validationEnvelope(path: String, e: ConfigError): JSONObject =
        JSONObject().apply {
            put("ok", false)
            put("error", "validation_failed")
            put("failed_path", path)
            put(
                "reason",
                "Invalid value for '$path': ${e.message ?: e.toString()}. " +
                    "Nothing was changed and no confirmation was requested.",
            )
            put(
                "user_message",
                "That change was not applied because part of it was invalid: " +
                    "${e.message ?: e.toString()}",
            )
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

    // -- collection payload pre-validation --
    //
    // Every collection add/remove is checked here, before the confirmation
    // dialog, against the same contract its add()/remove() enforces at
    // apply time: unknown keys, wrong types, missing required fields,
    // duplicate ids/natural keys (against current entries AND earlier rows
    // of this batch, via the planned sets) and transport exclusivity.
    // A batch that fails here changes nothing and never asks the user to
    // approve a set that cannot land whole. The collections still validate
    // again in add() — this is the early, batch-wide gate, not a
    // replacement. Semantic checks only the owning collection can make
    // (a $$ENV reference resolving, a duplicate model pair, a sub-agent
    // count limit, a group strategy token) run through the collection's
    // validateAdd/validateRemove, judged against the planned state after
    // earlier rows of this batch; anything that still fails at apply
    // (state moved during confirmation) rolls back, irreversible last.

    private fun payloadObj(
        coll: ConfigCollection,
        payload: ConfigValue,
    ): Map<String, ConfigValue> =
        (payload as? ConfigValue.Obj)?.value
            ?: throw ConfigError.InvalidValue(
                "${coll.basePath}.append expects a JSON object payload",
            )

    private fun rejectUnknownKeys(
        coll: ConfigCollection,
        d: Map<String, ConfigValue>,
        allowed: Set<String>,
    ) {
        val unknown = d.keys.filter { it !in allowed }
        if (unknown.isNotEmpty()) {
            throw ConfigError.InvalidValue(
                "unsupported key(s) for ${coll.basePath}.append: " +
                    unknown.sorted().joinToString(", "),
            )
        }
    }

    private fun requiredString(d: Map<String, ConfigValue>, key: String): String {
        val v = optionalString(d, key)
        if (v.isNullOrBlank()) throw ConfigError.InvalidValue("`$key` is required")
        return v
    }

    private fun optionalString(d: Map<String, ConfigValue>, key: String): String? =
        when (val v = d[key]) {
            null, ConfigValue.Null -> null
            is ConfigValue.Str -> v.value
            else -> throw ConfigError.InvalidValue("`$key` must be a string")
        }

    private fun optionalBool(d: Map<String, ConfigValue>, key: String) {
        when (val v = d[key]) {
            null, ConfigValue.Null, is ConfigValue.Bool -> Unit
            else -> throw ConfigError.InvalidValue("`$key` must be a boolean")
        }
    }

    private fun optionalInt(d: Map<String, ConfigValue>, key: String) {
        when (val v = d[key]) {
            null, ConfigValue.Null, is ConfigValue.Int -> Unit
            else -> throw ConfigError.InvalidValue("`$key` must be a whole number")
        }
    }

    private fun optionalStringList(d: Map<String, ConfigValue>, key: String) {
        when (val v = d[key]) {
            null, ConfigValue.Null -> Unit
            is ConfigValue.Arr -> v.value.forEach {
                if (it !is ConfigValue.Str) {
                    throw ConfigError.InvalidValue("`$key` must be an array of strings")
                }
            }
            else -> throw ConfigError.InvalidValue("`$key` must be an array of strings")
        }
    }

    /**
     * Validate one collection append. Returns the explicit child id when
     * the payload names one, and records the add in the planned sets so a
     * later row of the same batch is judged against the post-add state.
     */
    private fun validateCollectionAppend(
        coll: ConfigCollection,
        payload: ConfigValue,
        plannedIds: MutableSet<String>,
        plannedNames: HashMap<String, MutableSet<String>>,
        plannedChildCounts: HashMap<String, Int>,
        plannedEnvVarRemoves: Set<String>,
    ): String? {
        // The collection's own semantic validation first, judged
        // against the planned state BEFORE this row: a duplicate this
        // batch already removed does not block a re-add, and a count
        // limit sees earlier adds/removes of this batch.
        coll.validateAdd(
            payload,
            ConfigValidationContext(
                plannedChildIds = plannedIds.toSet(),
                plannedChildCount = plannedChildCounts.getOrPut(coll.basePath) {
                    coll.childIds().size
                },
                plannedEnvVarRemoves = plannedEnvVarRemoves.toSet(),
            ),
        )
        fun claimName(kind: String, name: String, existing: () -> Collection<String>) {
            val set = plannedNames.getOrPut(kind) {
                existing().map { it.trim().lowercase() }.toMutableSet()
            }
            val key = name.trim().lowercase()
            if (key in set) {
                throw ConfigError.InvalidValue(
                    "'$name' already exists in '${coll.basePath}' (or earlier in this batch)",
                )
            }
            set.add(key)
        }
        fun requireProviderInstance(instanceId: String) {
            val providers = ConfigRegistry.get().collection("providers") ?: return
            if (instanceId !in providers.childIds()) {
                throw ConfigError.InvalidValue("No provider instance with id $instanceId")
            }
        }
        val explicitId = when (coll.basePath) {
            "mcp" -> {
                // The collection's own parser is the contract: unknown
                // keys, types, required id, url/command exclusivity,
                // header/env shapes, oauth shape, timeout range.
                val created = McpCollection.serverFromPayload(payload)
                if (created.id in plannedIds) {
                    throw ConfigError.InvalidValue(
                        "MCP server '${created.id}' already exists",
                    )
                }
                plannedIds.add(created.id)
                created.id
            }
            "groups" -> {
                val d = payloadObj(coll, payload)
                rejectUnknownKeys(
                    coll, d,
                    setOf(
                        "name", "entries", "members", "strategy",
                        "fallback_strategy", "default_thinking_level",
                        "context_limit_tokens",
                    ),
                )
                requiredString(d, "name")
                optionalStringList(d, "entries")
                optionalStringList(d, "members")
                optionalString(d, "strategy")
                optionalString(d, "fallback_strategy")
                optionalString(d, "default_thinking_level")
                optionalInt(d, "context_limit_tokens")
                null
            }
            "models" -> {
                val d = payloadObj(coll, payload)
                rejectUnknownKeys(
                    coll, d,
                    setOf(
                        "instance_id", "provider_id", "model_id",
                        "display_name", "context_window", "max_output_tokens",
                        "supports_reasoning",
                    ),
                )
                val instanceId = optionalString(d, "instance_id")
                val providerId = optionalString(d, "provider_id")
                if (!instanceId.isNullOrBlank() && !providerId.isNullOrBlank() &&
                    instanceId != providerId
                ) {
                    throw ConfigError.InvalidValue(
                        "give instance_id or provider_id, not two different values",
                    )
                }
                val owner = instanceId?.takeIf { it.isNotBlank() }
                    ?: providerId?.takeIf { it.isNotBlank() }
                    ?: throw ConfigError.InvalidValue(
                        "`instance_id` (or `provider_id`) is required",
                    )
                requireProviderInstance(owner)
                val modelId = requiredString(d, "model_id")
                optionalString(d, "display_name")
                optionalInt(d, "context_window")
                optionalInt(d, "max_output_tokens")
                optionalBool(d, "supports_reasoning")
                claimName("models-pair", "$owner/$modelId") { emptyList() }
                null
            }
            "providers" -> {
                val d = payloadObj(coll, payload)
                rejectUnknownKeys(
                    coll, d,
                    setOf(
                        "providerType", "label", "credentialType",
                        "customBaseURL", "appendV1Suffix", "useResponsesAPI",
                        "azureMode", "apiKey",
                    ),
                )
                requiredString(d, "providerType")
                val label = requiredString(d, "label")
                optionalString(d, "credentialType")
                optionalString(d, "customBaseURL")
                optionalBool(d, "appendV1Suffix")
                optionalBool(d, "useResponsesAPI")
                optionalBool(d, "azureMode")
                // A credential in a non-string shape is refused, not
                // silently dropped (and never reaches display/audit).
                optionalString(d, "apiKey")
                claimName("providers-label", label) {
                    coll.childIds().mapNotNull { coll.entityLabel(it) }
                }
                null
            }
            "proxies" -> {
                val d = payloadObj(coll, payload)
                rejectUnknownKeys(
                    coll, d,
                    setOf("type", "host", "port", "name", "username", "bypass", "password"),
                )
                val kind = optionalString(d, "type")?.lowercase()
                if (kind != null && kind !in setOf("socks5", "http", "https")) {
                    throw ConfigError.InvalidValue("type must be one of: socks5, http, https")
                }
                requiredString(d, "host")
                when (val port = d["port"]) {
                    null, ConfigValue.Null -> Unit
                    is ConfigValue.Int -> if (port.value !in 1..65535) {
                        throw ConfigError.InvalidValue("port must be an integer 1-65535")
                    }
                    else -> throw ConfigError.InvalidValue("port must be an integer 1-65535")
                }
                optionalString(d, "name")
                optionalString(d, "username")
                when (val bypass = d["bypass"]) {
                    null, ConfigValue.Null, is ConfigValue.Str -> Unit
                    is ConfigValue.Arr -> bypass.value.forEach {
                        if (it !is ConfigValue.Str) {
                            throw ConfigError.InvalidValue(
                                "bypass must be an array of strings or a comma-separated string",
                            )
                        }
                    }
                    else -> throw ConfigError.InvalidValue(
                        "bypass must be an array of strings or a comma-separated string",
                    )
                }
                optionalString(d, "password")
                null
            }
            "subagents" -> {
                val d = payloadObj(coll, payload)
                rejectUnknownKeys(
                    coll, d,
                    setOf(
                        "name", "description", "instructions", "model_group",
                        "thinking", "position",
                    ),
                )
                val name = requiredString(d, "name")
                requiredString(d, "description")
                optionalString(d, "instructions")
                val group = optionalString(d, "model_group")?.trim()
                if (!group.isNullOrEmpty()) {
                    val groups = ConfigRegistry.get().collection("groups")
                    if (groups != null && group !in groups.childIds() &&
                        groups.childIds().none { groups.entityLabel(it) == group }
                    ) {
                        throw ConfigError.InvalidValue("No model group '$group'")
                    }
                }
                optionalString(d, "thinking")
                optionalInt(d, "position")
                claimName("subagents-name", name) {
                    coll.childIds().mapNotNull { coll.entityLabel(it) }
                }
                null
            }
            "thinkingrules" -> {
                val d = payloadObj(coll, payload)
                rejectUnknownKeys(
                    coll, d,
                    setOf("provider", "label", "scope", "wire_format"),
                )
                val provider = requiredString(d, "provider")
                requireProviderInstance(provider)
                requiredString(d, "label")
                optionalString(d, "scope")
                val wfJson = when (val wf = d["wire_format"]) {
                    is ConfigValue.Obj -> wf.jsonString()
                    is ConfigValue.Str -> wf.value
                    else -> throw ConfigError.InvalidValue(
                        "`wire_format` is required (JSON object)",
                    )
                }
                if (ThinkingRuleCoding.decodeWireFormat(wfJson) == null) {
                    throw ConfigError.InvalidValue("unrecognized wire_format")
                }
                null
            }
            else -> {
                // A collection this bridge does not know: require an object
                // payload and judge an explicit id against the planned set.
                // Its own add() remains the authority on the rest.
                val d = payloadObj(coll, payload)
                val id = optionalString(d, "id")?.trim()?.takeIf { it.isNotEmpty() }
                if (id != null) {
                    if (id in plannedIds) {
                        throw ConfigError.InvalidValue(
                            "Entry '$id' already exists in '${coll.basePath}'",
                        )
                    }
                    plannedIds.add(id)
                }
                id
            }
        }
        plannedChildCounts[coll.basePath] =
            (plannedChildCounts[coll.basePath] ?: coll.childIds().size) + 1
        return explicitId
    }

    /**
     * Validate one collection remove: a non-empty string id that exists in
     * the planned state (so a double remove, or removing an entry an
     * earlier row already removed, fails before confirmation).
     */
    private fun validateCollectionRemove(
        coll: ConfigCollection,
        payload: ConfigValue,
        plannedIds: MutableSet<String>,
        plannedNames: HashMap<String, MutableSet<String>>,
        plannedChildCounts: HashMap<String, Int>,
        plannedEnvVarRemoves: MutableSet<String>,
    ): String {
        val entryId = (payload as? ConfigValue.Str)?.value?.takeIf { it.isNotEmpty() }
            ?: throw ConfigError.InvalidValue(
                "${coll.basePath}.remove expects a string entry id",
            )
        // Models still accept the legacy ~d-escaped id form; judge it
        // against the raw id the planned set holds, and return the raw
        // (canonical) id for snapshot/child-key purposes.
        val canonicalId = when {
            entryId in plannedIds -> entryId
            coll.basePath == "models" ->
                ModelsCollection.decodeLegacySegment(entryId).takeIf { it in plannedIds }
            else -> null
        } ?: throw ConfigError.InvalidValue(
            "No entry '$entryId' in '${coll.basePath}' to remove " +
                "(already removed, or never existed)",
        )
        if (coll.basePath == "subagents" && canonicalId == "general") {
            throw ConfigError.InvalidValue(
                "The built-in sub agent cannot be deleted; change its model " +
                    "and instructions instead.",
            )
        }
        if (coll.basePath == "models") {
            val isCustom = coll.fields(canonicalId)
                .firstOrNull { it.path.substringAfterLast('.') == "isCustom" }
                ?.let { try { it.read() } catch (_: Throwable) { null } }
            if (isCustom == ConfigValue.Bool(false)) {
                throw ConfigError.InvalidValue(
                    "Only custom-added models can be removed; use " +
                        "`set models.$canonicalId.isHidden true` for API-reported models",
                )
            }
        }
        // The collection's own semantic validation, while the planned
        // set still contains the id (an entry added earlier in this
        // batch has no current state to judge).
        coll.validateRemove(
            canonicalId,
            ConfigValidationContext(
                plannedChildIds = plannedIds.toSet(),
                plannedChildCount = plannedChildCounts.getOrPut(coll.basePath) {
                    coll.childIds().size
                },
                plannedEnvVarRemoves = plannedEnvVarRemoves.toSet(),
            ),
        )
        plannedIds.remove(canonicalId)
        plannedChildCounts[coll.basePath] =
            ((plannedChildCounts[coll.basePath] ?: coll.childIds().size) - 1)
                .coerceAtLeast(0)
        if (coll.basePath == "envvars") plannedEnvVarRemoves.add(canonicalId)
        // Free the entry's natural key so remove-then-re-add of the same
        // name/label later in this batch validates against planned state.
        // Seed the planned set first if no append has claimed yet, or the
        // later claim would re-read the not-yet-removed entry as existing.
        val nameKind = when (coll.basePath) {
            "subagents" -> "subagents-name"
            "providers" -> "providers-label"
            else -> null
        }
        if (nameKind != null) {
            plannedNames.getOrPut(nameKind) {
                coll.childIds().mapNotNull { coll.entityLabel(it) }
                    .map { it.trim().lowercase() }.toMutableSet()
            }
        }
        coll.entityLabel(canonicalId)?.trim()?.lowercase()?.let { label ->
            plannedNames.values.forEach { it.remove(label) }
        }
        return canonicalId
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
    /**
     * Re-mask a stored audit value on the way out. Rows written before
     * deep redaction may hold a credential in an unexpected shape or
     * embedded in a url/command/note; the CLI view must not hand it back.
     */
    private fun redactAuditJSON(key: String, json: String): String {
        val decoded = ConfigValue.decode(json)
            ?: return ConfigValue.redactSensitiveText(json)
        val leaf = key.substringAfterLast('.')
        val masked = if (ConfigValue.isSensitiveKey(leaf)) {
            ConfigValue.maskSecretValue(decoded)
        } else {
            decoded.redactingSecrets()
        }
        return masked.jsonString()
    }

    private fun auditEntryDict(e: ConfigAuditEntry): JSONObject = JSONObject().apply {
        put("id", e.id)
        put("at", isoFormatter.format(Date(e.at)))
        put("actor", e.actor.raw)
        put("scope", e.scope)
        put("key", e.key)
        put("old", redactAuditJSON(e.key, e.oldValueJSON))
        put("new", redactAuditJSON(e.key, e.newValueJSON))
        put("status", e.status.raw)
        if (e.sessionId != null) put("session_id", e.sessionId)
        if (e.confirmedAt != null) put("confirmed_at", isoFormatter.format(Date(e.confirmedAt)))
        if (e.revertOf != null) put("revert_of", e.revertOf)
        if (!e.caption.isNullOrEmpty()) put("caption", ConfigValue.sanitizeCaption(e.caption))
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
        // Atomic claim, in-process first, then the database: two
        // concurrent reverts of the same entry — in this process or
        // another — must not both apply. The loser is refused here;
        // the winner's success flips the row to REVERTED, so a later
        // retry is refused by the status check above. A failed,
        // rejected or timed-out revert releases both claims so it can
        // be retried at once.
        if (!revertClaims.add(id)) return JSONObject().apply {
            put("ok", false)
            put("error", "revert_in_progress")
            put("reason", "A revert of audit entry '$id' is already in progress.")
        }
        val claimToken = try {
            ConfigAuditLog.get().claimRevert(id)
        } catch (t: Throwable) {
            revertClaims.remove(id)
            throw t
        }
        if (claimToken == null) {
            revertClaims.remove(id)
            return JSONObject().apply {
                put("ok", false)
                put("error", "revert_in_progress")
                put("reason", "A revert of audit entry '$id' is already in progress.")
            }
        }
        var result: JSONObject? = null
        try {
            result = auditRevertClaimed(entry, actorRaw, sessionId, skipConfirmation, claimToken)
            return result
        } finally {
            if (result?.optBoolean("ok", false) != true) {
                // Best effort: a failed release only delays a retry
                // until the claim lease expires; it must not mask the
                // revert's own result or exception.
                runCatching { ConfigAuditLog.get().releaseRevertClaim(id, claimToken) }
            }
            revertClaims.remove(id)
        }
    }

    private fun auditRevertClaimed(
        entry: ConfigAuditEntry,
        actorRaw: String,
        sessionId: String?,
        skipConfirmation: Boolean,
        claimToken: Long,
    ): JSONObject {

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
            // The stored old value is the redacted copy. If redaction
            // actually masked part of it (a credential leaf, an embedded
            // url/command secret), replaying it would write the mask
            // itself; refuse instead of silently corrupting the field.
            if (entry.oldValueJSON.contains(ConfigValue.REDACTED) ||
                entry.oldValueJSON.contains("•••")
            ) {
                return JSONObject().apply {
                    put("ok", false)
                    put("error", "not_revertable")
                    put(
                        "reason",
                        "The previous value of '${entry.key}' contained a credential that " +
                            "was masked in the audit log, so it cannot be restored from " +
                            "there. Set it again directly if you still need it.",
                    )
                }
            }
            // Changed since the audited write? Reverting would overwrite
            // the newer value with the stale snapshot. Compare redacted
            // forms, since the stored new value is the redacted copy.
            val recordedNew = ConfigValue.decode(entry.newValueJSON)
            val current = try {
                field.read()
            } catch (_: Throwable) {
                null
            }
            if (recordedNew != null && current != null &&
                !entry.newValueJSON.contains("•••")
            ) {
                val leaf = entry.key.substringAfterLast('.')
                val currentAudit = if (ConfigValue.isSensitiveKey(leaf)) {
                    ConfigValue.maskSecretValue(current)
                } else {
                    current.redactingSecrets()
                }
                if (currentAudit != recordedNew) {
                    return JSONObject().apply {
                        put("ok", false)
                        put("error", "conflict")
                        put(
                            "reason",
                            "'${entry.key}' has changed since that audit entry was " +
                                "applied; reverting it would overwrite the newer value. " +
                                "Review the current value and change it directly if needed.",
                        )
                    }
                }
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
                // Lineage: the revert's own audit row (applied, rejected
                // or timed out) points back at the entry it undoes, so a
                // successful undo is itself audited and traceable.
                revertOf = entry.id,
            )
        }
        if (res.optBoolean("ok", false)) {
            // Conditional on still holding the claim: if the lease was
            // taken over while confirmation waited, the other claimant
            // owns the row's flip. The revert itself already landed,
            // so this only logs — it must not fail the response.
            if (!ConfigAuditLog.get().markReverted(entry.id, claimToken)) {
                AppLogger.warning(
                    TAG,
                    "revert of ${entry.id} applied but its claim was lost; " +
                        "row left for the current claimant",
                )
            }
            res.put("revert_of", entry.id)
        }
        return res
    }
}
