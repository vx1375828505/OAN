package com.ai.assistance.quro.plugin

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.util.UUID

/**
 * [T-oao-plugin-system] Dedicated plugin storage, pending intake, check/confirm
 * lifecycle, installation ordering, and safe uninstall isolated from user novels
 * and exported files.
 */
data class PendingPluginItem(
    val pendingId: String,
    val fileName: String,
    val packageFile: File,
    val displayName: String,
    val version: String?,
    val summary: String,
    val sha256: String?,
    val source: PluginImportSource,
    val addedAtMs: Long,
)

enum class PluginImportSource(val wireName: String) {
    LOCAL_PICKER("local_picker"),
    BROWSER_DOWNLOAD("browser_download"),
    PENDING_DIR_SCAN("pending_dir_scan");

    companion object {
        fun fromWire(raw: String?): PluginImportSource =
            entries.firstOrNull { it.wireName == raw } ?: PENDING_DIR_SCAN
    }
}

data class InstalledPluginItem(
    val pluginId: String,
    val name: String,
    val version: String,
    val summary: String,
    val installSequence: Long,
    val installedAtMs: Long,
    val installDir: File,
    val entry: PluginEntrySpec?,
) {
    val hasDisplayUi: Boolean get() = entry?.kind?.hasDisplayUi == true

    fun resolveEntryFile(): File? {
        val spec = entry ?: return null
        if (!spec.kind.hasDisplayUi) return null
        val normalized = PluginPackageReader.normalizeEntryPath(spec.path) ?: return null
        val root = installDir.canonicalFile
        val target = File(root, normalized).canonicalFile
        if (!target.path.startsWith(root.path + File.separator)) return null
        return target.takeIf { it.isFile }
    }
}

data class ActivePluginCheckDialog(
    val pendingId: String,
    val verdict: PluginCheckVerdict,
)

data class PluginRegistrySnapshot(
    val pending: List<PendingPluginItem> = emptyList(),
    val installed: List<InstalledPluginItem> = emptyList(),
    val activeDialog: ActivePluginCheckDialog? = null,
    val checkingPendingId: String? = null,
) {
    /**
     * Plugins rendered inside Sidebar -> More: only installed plugins that declare
     * a display UI, strictly ordered by installation sequence (oldest first).
     * Never includes pending packages, headless plugins, or drag/pin metadata.
     */
    fun moreToolsPlugins(): List<InstalledPluginItem> =
        installed
            .filter { it.hasDisplayUi }
            .sortedBy { it.installSequence }
}

fun interface PluginRuntimeStopper {
    fun onStopPlugin(pluginId: String)
}

class PluginManager(
    val baseDir: File,
    private val runtimeStopper: PluginRuntimeStopper = PluginRuntimeStopper {},
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val registryWriter: (File, String) -> Unit = ::atomicWriteTextFile,
    private val onPostCommitBeforeCleanup: () -> Unit = {},
) {
    val pendingDir: File = File(baseDir, "pending")
    val installedDir: File = File(baseDir, "installed")
    private val registryFile: File = File(baseDir, "registry.json")
    private val txJournalFile: File = File(baseDir, TX_JOURNAL_FILE_NAME)

    private val lock = Any()
    private var nextSequence: Long = 1L
    private val pendingItems = mutableListOf<PendingPluginItem>()
    private val installedItems = mutableListOf<InstalledPluginItem>()
    private val approvedChecks = mutableMapOf<String, ApprovedCheck>()

    private data class ApprovedCheck(
        val pendingId: String,
        val sha256: String,
        val verdict: PluginCheckVerdict,
        val inspection: PluginPackageReader.PackageInspection.Valid,
    )

    private data class InstallTxJournal(
        val pluginId: String,
        val targetDirName: String,
        val stagingDirName: String,
        val backupDirName: String?,
        val hadExistingTarget: Boolean,
        val newVersion: String,
        val installedAtMs: Long,
        val pendingFileName: String? = null,
        val pendingSha256: String? = null,
    ) {
        fun toJson(): JSONObject = JSONObject().apply {
            put("pluginId", pluginId)
            put("targetDirName", targetDirName)
            put("stagingDirName", stagingDirName)
            if (backupDirName != null) put("backupDirName", backupDirName)
            put("hadExistingTarget", hadExistingTarget)
            put("newVersion", newVersion)
            put("installedAtMs", installedAtMs)
            if (pendingFileName != null) put("pendingFileName", pendingFileName)
            if (pendingSha256 != null) put("pendingSha256", pendingSha256)
        }

        companion object {
            fun fromJson(obj: JSONObject): InstallTxJournal? {
                val pluginId = obj.optString("pluginId", "").trim()
                val targetDirName = obj.optString("targetDirName", "").trim()
                val stagingDirName = obj.optString("stagingDirName", "").trim()
                val backupDirName = obj.optString("backupDirName", "").trim().takeIf { it.isNotEmpty() }
                val pendingFileName = obj.optString("pendingFileName", "").trim().takeIf { it.isNotEmpty() }
                val pendingSha256 = obj.optString("pendingSha256", "").trim().takeIf { it.isNotEmpty() }
                if (!PluginFormat.isValidPluginId(pluginId)) return null
                if (!isSafeChildDirName(targetDirName) || targetDirName != pluginId) return null
                if (!isSafeChildDirName(stagingDirName) || !stagingDirName.startsWith(STAGING_PREFIX)) return null
                if (backupDirName != null && (!isSafeChildDirName(backupDirName) || !backupDirName.startsWith(BACKUP_PREFIX))) {
                    return null
                }
                if (pendingFileName != null && (!isSafeChildDirName(pendingFileName) || !PluginFormat.isSupportedFileName(pendingFileName))) {
                    return null
                }
                return InstallTxJournal(
                    pluginId = pluginId,
                    targetDirName = targetDirName,
                    stagingDirName = stagingDirName,
                    backupDirName = backupDirName,
                    hadExistingTarget = obj.optBoolean("hadExistingTarget", false),
                    newVersion = obj.optString("newVersion", ""),
                    installedAtMs = obj.optLong("installedAtMs", -1L),
                    pendingFileName = pendingFileName,
                    pendingSha256 = pendingSha256,
                )
            }
        }
    }

    private val _state = MutableStateFlow(PluginRegistrySnapshot())
    val state: StateFlow<PluginRegistrySnapshot> = _state.asStateFlow()

    init {
        pendingDir.mkdirs()
        installedDir.mkdirs()
        synchronized(lock) {
            loadRegistryLocked()
            if (recoverInstallTransactionsLocked()) {
                loadRegistryLocked()
            }
            scanPendingDirectoryLocked()
            publishStateLocked()
        }
    }

    /** Import a local `.oaoplugin` stream into the dedicated pending directory only. */
    fun importFromStream(
        input: InputStream,
        displayFileName: String,
        source: PluginImportSource = PluginImportSource.LOCAL_PICKER,
    ): PendingPluginItem? {
        if (!PluginFormat.isSupportedFileName(displayFileName)) return null
        pendingDir.mkdirs()
        val tempFile = File(pendingDir, ".import-${UUID.randomUUID()}.tmp")
        return try {
            var written = 0L
            FileOutputStream(tempFile).use { fos ->
                val buf = ByteArray(16 * 1024)
                while (true) {
                    val read = input.read(buf)
                    if (read <= 0) break
                    written += read
                    if (written > PluginFormat.MAX_PACKAGE_BYTES) {
                        tempFile.delete()
                        return null
                    }
                    fos.write(buf, 0, read)
                }
            }
            if (written <= 0L) {
                tempFile.delete()
                return null
            }
            val item = commitPendingFile(tempFile, displayFileName, source)
            if (item == null) tempFile.delete()
            item
        } catch (_: Exception) {
            tempFile.delete()
            null
        }
    }

    /** Import an existing `.oaoplugin` file into the dedicated pending directory only. */
    fun importFromFile(
        sourceFile: File,
        source: PluginImportSource = PluginImportSource.LOCAL_PICKER,
    ): PendingPluginItem? {
        if (!sourceFile.isFile || !PluginFormat.isSupportedFileName(sourceFile.name)) return null
        return sourceFile.inputStream().use { importFromStream(it, sourceFile.name, source) }
    }

    /**
     * Route a completed built-in browser download into the dedicated pending directory.
     * Downloaded packages are NEVER auto-installed or auto-executed.
     */
    fun ingestBrowserDownload(downloadedFile: File): PendingPluginItem? =
        importFromFile(downloadedFile, PluginImportSource.BROWSER_DOWNLOAD)

    /** Automatically discover `.oaoplugin` files placed in the dedicated pending directory. */
    fun scanPendingDirectory(): List<PendingPluginItem> = synchronized(lock) {
        scanPendingDirectoryLocked()
        publishStateLocked()
        pendingItems.toList()
    }

    /**
     * Read-only compatibility check triggered by "AI Check & Install".
     * Never extracts payload files and never runs plugin code.
     */
    suspend fun checkCompatibility(
        pendingId: String,
        host: OaoHostEnvironment,
        aiInspector: PluginAiInspector,
    ): ActivePluginCheckDialog {
        val pending = synchronized(lock) {
            val found = pendingItems.firstOrNull { it.pendingId == pendingId }
                ?: throw IllegalArgumentException("Pending plugin not found: $pendingId")
            _state.value = _state.value.copy(checkingPendingId = pendingId)
            found
        }

        var completedNormally = false
        try {
            val inspection = PluginPackageReader.inspectPackage(pending.packageFile)
            val verdict = PluginCompatibilityChecker.evaluate(inspection, host, aiInspector)
            val dialog = ActivePluginCheckDialog(pendingId = pendingId, verdict = verdict)

            synchronized(lock) {
                if (verdict.available && inspection is PluginPackageReader.PackageInspection.Valid) {
                    approvedChecks[pendingId] = ApprovedCheck(
                        pendingId = pendingId,
                        sha256 = inspection.sha256,
                        verdict = verdict,
                        inspection = inspection,
                    )
                } else {
                    approvedChecks.remove(pendingId)
                }
                _state.value = _state.value.copy(
                    activeDialog = dialog,
                    checkingPendingId = null,
                )
            }
            completedNormally = true
            return dialog
        } finally {
            if (!completedNormally) {
                synchronized(lock) {
                    if (_state.value.checkingPendingId == pendingId) {
                        _state.value = _state.value.copy(checkingPendingId = null)
                    }
                }
            }
        }
    }

    /** Dismiss result dialog (user tapped "No" or top-left "×"). Leaves plugin uninstalled. */
    fun dismissCheckDialog() {
        synchronized(lock) {
            val currentDialog = _state.value.activeDialog
            if (currentDialog != null) {
                approvedChecks.remove(currentDialog.pendingId)
            }
            _state.value = _state.value.copy(activeDialog = null)
        }
    }

    /**
     * Install a pending plugin ONLY after a passing compatibility check (user tapped "Yes").
     * Preserves strict FIFO installation order via monotonically increasing `installSequence`.
     * Uses a durable `install-tx.json` journal, atomic same-directory renames, and
     * persist-before-cleanup so crashes or registry write failures never lose an existing install.
     */
    fun confirmInstall(pendingId: String): InstalledPluginItem = synchronized(lock) {
        check(!txJournalFile.exists()) {
            "Previous plugin install transaction has not been recovered yet."
        }
        val pending = pendingItems.firstOrNull { it.pendingId == pendingId }
            ?: throw IllegalStateException("Pending plugin not found: $pendingId")
        val approval = approvedChecks[pendingId]
            ?: throw IllegalStateException("Plugin has not passed compatibility check.")
        check(approval.verdict.available) { "Cannot install an incompatible plugin." }

        val currentSha = PluginPackageReader.computeSha256(pending.packageFile)
        check(currentSha == approval.sha256) { "Plugin package changed after compatibility check." }

        val manifest = approval.inspection.manifest
        check(PluginFormat.isValidPluginId(manifest.id)) { "Invalid plugin id: ${manifest.id}" }

        installedDir.mkdirs()
        val targetDir = File(installedDir, manifest.id)
        val existing = installedItems.firstOrNull { it.pluginId == manifest.id }
        val hadExistingTarget = targetDir.exists()
        val stagingDirName = "$STAGING_PREFIX${manifest.id}-${UUID.randomUUID()}"
        val backupDirName = if (hadExistingTarget) "$BACKUP_PREFIX${manifest.id}-${UUID.randomUUID()}" else null
        val stagingDir = File(installedDir, stagingDirName)
        val backupDir = backupDirName?.let { File(installedDir, it) }

        val nextSequenceValue = if (existing != null) nextSequence else nextSequence + 1L
        val sequence = existing?.installSequence ?: nextSequence
        val installedAtMs = clock()
        val installed = InstalledPluginItem(
            pluginId = manifest.id,
            name = manifest.name,
            version = manifest.version,
            summary = approval.verdict.summary.ifBlank { manifest.summary },
            installSequence = sequence,
            installedAtMs = installedAtMs,
            installDir = targetDir,
            entry = manifest.entry,
        )

        // 1) Extract into isolated staging directory first; failures leave any existing install intact.
        try {
            PluginPackageReader.extractValidatedPackage(pending.packageFile, stagingDir)
        } catch (t: Throwable) {
            stagingDir.deleteRecursively()
            throw t
        }

        // 2) Stop any running instance of the existing plugin before swapping directories.
        if (existing != null || hadExistingTarget) {
            runCatching { runtimeStopper.onStopPlugin(manifest.id) }
        }

        // 3) Persist durable transaction journal BEFORE mutating targetDir.
        val pendingRoot = runCatching { pendingDir.canonicalFile }.getOrNull()
        val pendingCanonical = runCatching { pending.packageFile.canonicalFile }.getOrNull()
        val trackedPendingFileName = if (
            pendingRoot != null &&
            pendingCanonical != null &&
            pendingCanonical.parentFile == pendingRoot &&
            isSafeChildDirName(pendingCanonical.name) &&
            PluginFormat.isSupportedFileName(pendingCanonical.name)
        ) {
            pendingCanonical.name
        } else {
            null
        }
        val journal = InstallTxJournal(
            pluginId = manifest.id,
            targetDirName = manifest.id,
            stagingDirName = stagingDirName,
            backupDirName = backupDirName,
            hadExistingTarget = hadExistingTarget,
            newVersion = manifest.version,
            installedAtMs = installedAtMs,
            pendingFileName = trackedPendingFileName,
            pendingSha256 = currentSha,
        )
        try {
            atomicWriteTextFile(txJournalFile, journal.toJson().toString(2))
        } catch (t: Throwable) {
            stagingDir.deleteRecursively()
            throw t
        }

        // 4) Atomically move old install aside and promote staging into targetDir.
        var backupCreated = false
        var promotedStaging = false
        try {
            if (hadExistingTarget && backupDir != null) {
                check(moveDirectoryAtomic(targetDir, backupDir)) {
                    "Failed to atomically back up existing plugin directory before upgrade: ${manifest.id}"
                }
                backupCreated = true
            }
            check(moveDirectoryAtomic(stagingDir, targetDir)) {
                "Failed to atomically move staged plugin directory into place: ${manifest.id}"
            }
            promotedStaging = true
        } catch (t: Throwable) {
            rollbackFailedInstallLocked(
                targetDir = targetDir,
                stagingDir = stagingDir,
                backupDir = backupDir,
                backupCreated = backupCreated,
                promotedStaging = promotedStaging,
            )
            throw t
        }

        // 5) Build next registry snapshot and persist registry.json BEFORE deleting backup or pending.
        val nextInstalledItems = (installedItems.filterNot { it.pluginId == manifest.id } + installed)
            .sortedBy { it.installSequence }
        val nextPendingItems = pendingItems.filterNot { it.pendingId == pendingId }

        try {
            persistRegistrySnapshotLocked(
                sequenceValue = nextSequenceValue,
                pendingSnapshot = nextPendingItems,
                installedSnapshot = nextInstalledItems,
            )
        } catch (t: Throwable) {
            rollbackFailedInstallLocked(
                targetDir = targetDir,
                stagingDir = stagingDir,
                backupDir = backupDir,
                backupCreated = backupCreated,
                promotedStaging = promotedStaging,
            )
            throw t
        }

        // 6) Commit in-memory state ONLY after registry.json is durably persisted.
        nextSequence = nextSequenceValue
        installedItems.clear()
        installedItems.addAll(nextInstalledItems)
        pendingItems.clear()
        pendingItems.addAll(nextPendingItems)
        approvedChecks.remove(pendingId)
        _state.value = PluginRegistrySnapshot(
            pending = pendingItems.toList(),
            installed = installedItems.toList(),
            activeDialog = null,
            checkingPendingId = null,
        )

        // Optional test hook simulating process crash AFTER registry commit and BEFORE cleanup.
        onPostCommitBeforeCleanup()

        // 7) Finalize transaction: clean up backup and pending package BEFORE removing the journal,
        // so any crash before cleanup finishes is safely completed on next startup recovery.
        val backupCleaned = if (backupCreated && backupDir != null) {
            runCatching { backupDir.deleteRecursively() }.getOrDefault(false) || !backupDir.exists()
        } else {
            true
        }
        val pendingCleaned = runCatching { deletePendingFileSafely(pending.packageFile) }.getOrDefault(false)
        if (backupCleaned && pendingCleaned) {
            runCatching { txJournalFile.delete() }
        }

        installed
    }

    private fun rollbackFailedInstallLocked(
        targetDir: File,
        stagingDir: File,
        backupDir: File?,
        backupCreated: Boolean,
        promotedStaging: Boolean,
    ) {
        if (promotedStaging) {
            val movedBack = moveDirectoryAtomic(targetDir, stagingDir)
            if (!movedBack && !backupCreated) {
                // Fresh install rollback: remove uncommitted targetDir if rename back failed.
                runCatching { targetDir.deleteRecursively() }
            }
            if (!movedBack && backupCreated) {
                // Cannot safely clear targetDir to restore backup; keep BOTH backupDir and journal!
                return
            }
        }
        if (backupCreated && backupDir != null) {
            val restored = if (!targetDir.exists()) {
                moveDirectoryAtomic(backupDir, targetDir)
            } else {
                false
            }
            if (!restored) {
                // CRITICAL: never delete backupDir or journal when restore fails.
                return
            }
        }
        runCatching { stagingDir.deleteRecursively() }
        runCatching { txJournalFile.delete() }
    }

    /**
     * Uninstall an installed plugin: stop it first, remove its icon and install folder,
     * preserve the relative order of all remaining plugins, and NEVER touch user files.
     */
    fun uninstall(pluginId: String): Boolean = synchronized(lock) {
        val target = installedItems.firstOrNull { it.pluginId == pluginId } ?: return false
        runCatching { runtimeStopper.onStopPlugin(pluginId) }
        val root = installedDir.canonicalFile
        val targetCanonical = target.installDir.canonicalFile
        if (targetCanonical.path.startsWith(root.path + File.separator)) {
            targetCanonical.deleteRecursively()
        }
        installedItems.removeAll { it.pluginId == pluginId }
        persistRegistryLocked()
        publishStateLocked()
        true
    }

    fun moreToolsPlugins(): List<InstalledPluginItem> = _state.value.moreToolsPlugins()

    fun findInstalled(pluginId: String): InstalledPluginItem? =
        _state.value.installed.firstOrNull { it.pluginId == pluginId }

    private fun commitPendingFile(
        tempFile: File,
        displayFileName: String,
        source: PluginImportSource,
    ): PendingPluginItem? {
        val safeBaseName = sanitizeFileName(displayFileName)
        val sha256 = runCatching { PluginPackageReader.computeSha256(tempFile) }.getOrNull()
        val destName = if (sha256 != null) {
            val stem = safeBaseName.dropLast(PluginFormat.EXTENSION_DOT.length).ifBlank { "plugin" }
            "${stem}-${sha256.take(8)}${PluginFormat.EXTENSION_DOT}"
        } else {
            safeBaseName
        }
        val destFile = File(pendingDir, destName)
        if (destFile.exists()) {
            tempFile.delete()
        } else if (!tempFile.renameTo(destFile)) {
            tempFile.copyTo(destFile, overwrite = true)
            tempFile.delete()
        }

        val item = buildPendingItem(destFile, displayFileName, source, sha256)
        synchronized(lock) {
            val existingIdx = pendingItems.indexOfFirst {
                it.packageFile.canonicalPath == destFile.canonicalPath ||
                    (sha256 != null && it.sha256 == sha256)
            }
            if (existingIdx >= 0) {
                val kept = pendingItems[existingIdx]
                publishStateLocked()
                return kept
            }
            pendingItems += item
            persistRegistryLocked()
            publishStateLocked()
        }
        return item
    }

    private fun buildPendingItem(
        file: File,
        displayFileName: String,
        source: PluginImportSource,
        knownSha256: String?,
    ): PendingPluginItem {
        val inspection = PluginPackageReader.inspectPackage(file)
        return when (inspection) {
            is PluginPackageReader.PackageInspection.Valid -> PendingPluginItem(
                pendingId = "pending_${(knownSha256 ?: inspection.sha256).take(12)}_${UUID.randomUUID().toString().take(6)}",
                fileName = displayFileName,
                packageFile = file,
                displayName = inspection.manifest.name.ifBlank { PluginPackageReader.fallbackDisplayName(displayFileName) },
                version = inspection.manifest.version.takeIf { it.isNotBlank() },
                summary = inspection.manifest.summary,
                sha256 = inspection.sha256,
                source = source,
                addedAtMs = clock(),
            )

            is PluginPackageReader.PackageInspection.Invalid -> PendingPluginItem(
                pendingId = "pending_${(knownSha256 ?: UUID.randomUUID().toString()).take(12)}_${UUID.randomUUID().toString().take(6)}",
                fileName = displayFileName,
                packageFile = file,
                displayName = inspection.fallbackName,
                version = null,
                summary = inspection.summaryFallback,
                sha256 = knownSha256,
                source = source,
                addedAtMs = clock(),
            )
        }
    }

    private fun scanPendingDirectoryLocked() {
        pendingDir.mkdirs()
        pendingItems.removeAll { !it.packageFile.isFile }
        val knownPaths = pendingItems.map { it.packageFile.canonicalPath }.toMutableSet()
        val files = pendingDir.listFiles()
            ?.filter { it.isFile && PluginFormat.isSupportedFileName(it.name) }
            ?.sortedBy { it.lastModified() }
            .orEmpty()

        for (file in files) {
            val canonical = file.canonicalPath
            if (canonical in knownPaths) continue
            val sha = runCatching { PluginPackageReader.computeSha256(file) }.getOrNull()
            pendingItems += buildPendingItem(file, file.name, PluginImportSource.PENDING_DIR_SCAN, sha)
            knownPaths += canonical
        }
    }

    private fun loadRegistryLocked() {
        pendingItems.clear()
        installedItems.clear()
        if (!registryFile.isFile) return
        val obj = runCatching { JSONObject(registryFile.readText(Charsets.UTF_8)) }.getOrNull() ?: return
        nextSequence = obj.optLong("nextSequence", 1L).coerceAtLeast(1L)

        val pendingRoot = runCatching { pendingDir.canonicalFile }.getOrNull()
        val pendingPrefix = pendingRoot?.let { it.path + File.separator }
        val pendingArr = obj.optJSONArray("pending") ?: JSONArray()
        for (i in 0 until pendingArr.length()) {
            val row = pendingArr.optJSONObject(i) ?: continue
            val path = row.optString("packagePath", "").trim()
            val file = if (path.isNotEmpty()) File(path) else continue
            val canonicalFile = runCatching { file.canonicalFile }.getOrNull() ?: continue
            if (pendingPrefix == null || !canonicalFile.path.startsWith(pendingPrefix) || !canonicalFile.isFile) {
                continue
            }
            if (!PluginFormat.isSupportedFileName(canonicalFile.name)) continue
            pendingItems += PendingPluginItem(
                pendingId = row.optString("pendingId", ""),
                fileName = row.optString("fileName", canonicalFile.name),
                packageFile = canonicalFile,
                displayName = row.optString("displayName", PluginPackageReader.fallbackDisplayName(canonicalFile.name)),
                version = row.optString("version", "").takeIf { it.isNotBlank() },
                summary = row.optString("summary", ""),
                sha256 = row.optString("sha256", "").takeIf { it.isNotBlank() },
                source = PluginImportSource.fromWire(row.optString("source", "")),
                addedAtMs = row.optLong("addedAtMs", 0L),
            )
        }

        val installedArr = obj.optJSONArray("installed") ?: JSONArray()
        for (i in 0 until installedArr.length()) {
            val row = installedArr.optJSONObject(i) ?: continue
            val pluginId = row.optString("pluginId", "").trim()
            if (!PluginFormat.isValidPluginId(pluginId)) continue
            val dir = File(installedDir, pluginId)
            if (!dir.isDirectory) continue
            val seq = row.optLong("installSequence", (i + 1).toLong())
            if (seq >= nextSequence) nextSequence = seq + 1L
            installedItems += InstalledPluginItem(
                pluginId = pluginId,
                name = row.optString("name", pluginId),
                version = row.optString("version", "0.0.0"),
                summary = row.optString("summary", ""),
                installSequence = seq,
                installedAtMs = row.optLong("installedAtMs", 0L),
                installDir = dir,
                entry = PluginEntrySpec.fromJson(row.optJSONObject("entry")),
            )
        }
        installedItems.sortBy { it.installSequence }
    }

    private fun deletePendingFileSafely(file: File): Boolean {
        val pendingRoot = runCatching { pendingDir.canonicalFile }.getOrNull() ?: return true
        val pendingPrefix = pendingRoot.path + File.separator
        val canonicalFile = runCatching { file.canonicalFile }.getOrNull() ?: return true
        if (!canonicalFile.path.startsWith(pendingPrefix) || !canonicalFile.isFile) {
            return true
        }
        runCatching { canonicalFile.delete() }
        return !canonicalFile.exists()
    }

    private fun deleteCommittedPendingFileSafely(
        pendingFileName: String?,
        expectedSha256: String?,
    ): Boolean {
        if (pendingFileName == null) return true
        if (!isSafeChildDirName(pendingFileName) || !PluginFormat.isSupportedFileName(pendingFileName)) {
            return false
        }
        val pendingRoot = runCatching { pendingDir.canonicalFile }.getOrNull() ?: return false
        val candidate = File(pendingRoot, pendingFileName)
        if (!candidate.exists()) return true
        if (!candidate.isFile) return false
        val canonicalFile = runCatching { candidate.canonicalFile }.getOrNull() ?: return false
        if (!canonicalFile.path.startsWith(pendingRoot.path + File.separator)) return false
        if (expectedSha256 != null) {
            val actualSha = runCatching { PluginPackageReader.computeSha256(canonicalFile) }.getOrNull()
            if (actualSha != expectedSha256) {
                // Preserve a different newly-imported package that happens to share the same name.
                return true
            }
        }
        runCatching { canonicalFile.delete() }
        return !canonicalFile.exists()
    }

    private fun moveDirectoryAtomic(src: File, dst: File): Boolean {
        if (!src.exists() || dst.exists()) return false
        val srcParent = runCatching { src.canonicalFile.parentFile }.getOrNull() ?: return false
        val dstParent = runCatching { dst.canonicalFile.parentFile }.getOrNull() ?: return false
        if (srcParent != dstParent) return false
        return src.renameTo(dst) && dst.exists() && !src.exists()
    }

    /**
     * Crash-safe startup recovery for interrupted installs/upgrades.
     *
     * - If `install-tx.json` exists, reconciles `targetDir` / `stagingDir` / `backupDir`
     *   against whether `registry.json` already committed that exact transaction.
     * - Never deletes `.backup-*` directories unconditionally; if restore fails or a
     *   backup is orphaned without a live `targetDir`, preserves it and keeps the journal.
     */
    private fun recoverInstallTransactionsLocked(): Boolean {
        var preserveBackups = false
        var activeStagingName: String? = null
        var activeBackupName: String? = null
        var restoredDiskState = false

        if (txJournalFile.exists()) {
            val journal = runCatching {
                InstallTxJournal.fromJson(JSONObject(txJournalFile.readText(Charsets.UTF_8)))
            }.getOrNull()

            if (journal == null) {
                // Corrupt/unreadable journal: never delete any backup directories blindly.
                preserveBackups = true
            } else {
                activeStagingName = journal.stagingDirName
                activeBackupName = journal.backupDirName

                val targetDir = File(installedDir, journal.targetDirName)
                val stagingDir = File(installedDir, journal.stagingDirName)
                val backupDir = journal.backupDirName?.let { File(installedDir, it) }
                val registryCommitted = installedItems.any {
                    it.pluginId == journal.pluginId &&
                        it.installedAtMs == journal.installedAtMs &&
                        it.version == journal.newVersion
                }

                val backupExists = backupDir?.exists() == true
                val targetExists = targetDir.exists()

                val recovered: Boolean = when {
                    registryCommitted -> {
                        // Registry already committed this exact transaction; finalize cleanup of backup, staging,
                        // and the exact committed pending package before scanPendingDirectoryLocked() runs.
                        val backupCleaned = if (backupExists && backupDir != null) {
                            runCatching { backupDir.deleteRecursively() }.getOrDefault(false) || !backupDir.exists()
                        } else {
                            true
                        }
                        val stagingCleaned = if (stagingDir.exists()) {
                            runCatching { stagingDir.deleteRecursively() }.getOrDefault(false) || !stagingDir.exists()
                        } else {
                            true
                        }
                        val pendingCleaned = deleteCommittedPendingFileSafely(
                            pendingFileName = journal.pendingFileName,
                            expectedSha256 = journal.pendingSha256,
                        )
                        backupCleaned && stagingCleaned && pendingCleaned
                    }
                    !targetExists && backupExists && backupDir != null -> {
                        // Interrupted after moving old plugin to backup and before promoting staging.
                        val restored = moveDirectoryAtomic(backupDir, targetDir)
                        if (restored) {
                            restoredDiskState = true
                            if (stagingDir.exists()) {
                                runCatching { stagingDir.deleteRecursively() }
                            }
                        }
                        restored
                    }
                    targetExists && backupExists && backupDir != null -> {
                        // Interrupted after promoting staging and before committing registry.json.
                        val movedNewAside = if (stagingDir.exists()) {
                            runCatching { stagingDir.deleteRecursively() }.isSuccess && !stagingDir.exists()
                        } else {
                            true
                        }
                        val displaced = movedNewAside && moveDirectoryAtomic(targetDir, stagingDir)
                        if (!displaced) {
                            false
                        } else {
                            val restored = moveDirectoryAtomic(backupDir, targetDir)
                            if (restored) {
                                restoredDiskState = true
                                runCatching { stagingDir.deleteRecursively() }
                            }
                            restored
                        }
                    }
                    targetExists && !backupExists && !journal.hadExistingTarget -> {
                        // Uncommitted fresh install with no prior version to restore.
                        runCatching { targetDir.deleteRecursively() }
                        runCatching { stagingDir.deleteRecursively() }
                        !targetDir.exists()
                    }
                    else -> {
                        // No backup left to restore; clean up uncommitted staging only.
                        if (stagingDir.exists()) {
                            runCatching { stagingDir.deleteRecursively() }
                        }
                        !backupExists
                    }
                }

                if (recovered) {
                    runCatching { txJournalFile.delete() }
                } else {
                    // Recovery failed: preserve journal and backups for safe manual/next-boot recovery.
                    preserveBackups = true
                }
            }
        }

        // Only delete leftover .staging-* directories (never committed).
        // NEVER unconditionally delete .backup-* directories.
        installedDir.listFiles()?.forEach { child ->
            if (!child.isDirectory) return@forEach
            val name = child.name
            if (name.startsWith(STAGING_PREFIX) && !(preserveBackups && name == activeStagingName)) {
                runCatching { child.deleteRecursively() }
            }
        }
        // Keep compiler happy about activeBackupName (retained intentionally for clarity/future hooks).
        if (preserveBackups && activeBackupName != null) {
            return restoredDiskState
        }
        return restoredDiskState
    }

    private fun persistRegistryLocked() {
        persistRegistrySnapshotLocked(
            sequenceValue = nextSequence,
            pendingSnapshot = pendingItems,
            installedSnapshot = installedItems,
        )
    }

    private fun persistRegistrySnapshotLocked(
        sequenceValue: Long,
        pendingSnapshot: List<PendingPluginItem>,
        installedSnapshot: List<InstalledPluginItem>,
    ) {
        baseDir.mkdirs()
        val obj = JSONObject().apply {
            put("nextSequence", sequenceValue)
            put(
                "pending",
                JSONArray().apply {
                    pendingSnapshot.forEach { p ->
                        put(
                            JSONObject().apply {
                                put("pendingId", p.pendingId)
                                put("fileName", p.fileName)
                                put("packagePath", p.packageFile.absolutePath)
                                put("displayName", p.displayName)
                                if (p.version != null) put("version", p.version)
                                put("summary", p.summary)
                                if (p.sha256 != null) put("sha256", p.sha256)
                                put("source", p.source.wireName)
                                put("addedAtMs", p.addedAtMs)
                            },
                        )
                    }
                },
            )
            put(
                "installed",
                JSONArray().apply {
                    installedSnapshot.sortedBy { it.installSequence }.forEach { ins ->
                        put(
                            JSONObject().apply {
                                put("pluginId", ins.pluginId)
                                put("name", ins.name)
                                put("version", ins.version)
                                put("summary", ins.summary)
                                put("installSequence", ins.installSequence)
                                put("installedAtMs", ins.installedAtMs)
                                if (ins.entry != null) put("entry", ins.entry.toJson())
                            },
                        )
                    }
                },
            )
        }
        registryWriter(registryFile, obj.toString(2))
    }

    private fun publishStateLocked() {
        _state.value = _state.value.copy(
            pending = pendingItems.toList(),
            installed = installedItems.sortedBy { it.installSequence },
        )
    }

    private fun sanitizeFileName(raw: String): String {
        val cleaned = raw.trim().replace(Regex("[^A-Za-z0-9._-]"), "_")
        return if (cleaned.lowercase().endsWith(PluginFormat.EXTENSION_DOT)) {
            cleaned
        } else {
            "$cleaned${PluginFormat.EXTENSION_DOT}"
        }
    }

    companion object {
        private const val BASE_DIR_NAME = "oao-plugins"
        internal const val TX_JOURNAL_FILE_NAME = "install-tx.json"
        internal const val STAGING_PREFIX = ".staging-"
        internal const val BACKUP_PREFIX = ".backup-"

        internal fun isSafeChildDirName(name: String): Boolean =
            name.isNotBlank() &&
                name != "." &&
                name != ".." &&
                !name.contains('/') &&
                !name.contains('\\') &&
                !name.contains('\u0000')

        internal fun atomicWriteTextFile(target: File, content: String) {
            val parent = target.parentFile ?: throw java.io.IOException("Missing parent directory for ${target.path}")
            parent.mkdirs()
            val tmp = File(parent, "${target.name}.tmp")
            try {
                FileOutputStream(tmp).use { fos ->
                    fos.write(content.toByteArray(Charsets.UTF_8))
                    fos.flush()
                    fos.fd.sync()
                }
                if (!tmp.renameTo(target)) {
                    throw java.io.IOException("Atomic rename failed: ${tmp.path} -> ${target.path}")
                }
            } catch (t: Throwable) {
                runCatching { tmp.delete() }
                throw t
            }
        }

        @Volatile
        private var instance: PluginManager? = null

        private val stopListeners = java.util.concurrent.ConcurrentHashMap<String, () -> Unit>()

        fun registerRuntimeStopListener(pluginId: String, onStop: () -> Unit) {
            stopListeners[pluginId] = onStop
        }

        fun unregisterRuntimeStopListener(pluginId: String) {
            stopListeners.remove(pluginId)
        }

        fun forContext(context: Context): PluginManager {
            return instance ?: synchronized(this) {
                instance ?: PluginManager(
                    baseDir = File(context.applicationContext.filesDir, BASE_DIR_NAME),
                    runtimeStopper = { pluginId ->
                        stopListeners.remove(pluginId)?.invoke()
                    },
                ).also { instance = it }
            }
        }
    }
}
