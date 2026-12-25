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
    val installTxId: String? = null,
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
    val packageSha256: String? = null,
    val source: PluginImportSource? = null,
    val existingVersion: String? = null,
    val requiredCapabilities: List<String> = emptyList(),
    val entryDescription: String? = null,
) {
    val isReplacement: Boolean get() = existingVersion != null
    val isDowngrade: Boolean
        get() {
            val old = existingVersion ?: return false
            val new = verdict.pluginVersion ?: return false
            return comparePluginVersions(new, old) < 0
        }
}

/** Numeric dotted-version comparison; non-numeric segments compare lexically. */
internal fun comparePluginVersions(a: String, b: String): Int {
    val aParts = a.trim().split('.', '-', '_')
    val bParts = b.trim().split('.', '-', '_')
    for (i in 0 until maxOf(aParts.size, bParts.size)) {
        val x = aParts.getOrElse(i) { "0" }
        val y = bParts.getOrElse(i) { "0" }
        val xn = x.toLongOrNull()
        val yn = y.toLongOrNull()
        val cmp = if (xn != null && yn != null) xn.compareTo(yn) else x.compareTo(y)
        if (cmp != 0) return cmp
    }
    return 0
}

data class PluginRegistrySnapshot(
    val pending: List<PendingPluginItem> = emptyList(),
    val installed: List<InstalledPluginItem> = emptyList(),
    val activeDialog: ActivePluginCheckDialog? = null,
    val checkingPendingId: String? = null,
    val installingPendingId: String? = null,
    val installRecoveryBlocked: Boolean = false,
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
    private val uninstallJournalFile: File = File(baseDir, UNINSTALL_JOURNAL_FILE_NAME)

    private val lock = Any()
    private var nextSequence: Long = 1L
    private val pendingItems = mutableListOf<PendingPluginItem>()
    private val installedItems = mutableListOf<InstalledPluginItem>()
    private val approvedChecks = mutableMapOf<String, ApprovedCheck>()
    private val deletedPendingFileNames = mutableSetOf<String>()
    private val activeImportTempNames = mutableSetOf<String>()
    private var installRecoveryBlocked = false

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
        val txId: String? = null,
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
            if (txId != null) put("txId", txId)
        }

        companion object {
            fun fromJson(obj: JSONObject): InstallTxJournal? {
                val pluginId = obj.optString("pluginId", "").trim()
                val targetDirName = obj.optString("targetDirName", "").trim()
                val stagingDirName = obj.optString("stagingDirName", "").trim()
                val backupDirName = obj.optString("backupDirName", "").trim().takeIf { it.isNotEmpty() }
                val pendingFileName = obj.optString("pendingFileName", "").trim().takeIf { it.isNotEmpty() }
                val pendingSha256 = obj.optString("pendingSha256", "").trim().takeIf { it.isNotEmpty() }
                val txId = obj.optString("txId", "").trim().takeIf { it.isNotEmpty() }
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
                    txId = txId,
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
            if (recoverUninstallTransactionLocked()) {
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
        synchronized(lock) {
            // Pending quota: bound count and total bytes so repeated browser
            // downloads cannot pile up storage without limit.
            if (pendingItems.size >= MAX_PENDING_ITEMS) return null
            if (pendingTotalBytesLocked() >= MAX_PENDING_TOTAL_BYTES) return null
        }
        val tempFile = File(pendingDir, ".import-${UUID.randomUUID()}.tmp")
        synchronized(lock) { activeImportTempNames += tempFile.name }
        return try {
            var written = 0L
            FileOutputStream(tempFile).use { fos ->
                val buf = ByteArray(16 * 1024)
                while (true) {
                    val read = input.read(buf)
                    if (read <= 0) break
                    written += read
                    val quotaLeft = synchronized(lock) {
                        MAX_PENDING_TOTAL_BYTES - pendingTotalBytesLocked()
                    }
                    if (written > PluginFormat.MAX_PACKAGE_BYTES || written > quotaLeft) {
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
        } finally {
            synchronized(lock) { activeImportTempNames -= tempFile.name }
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
            val busyWith = _state.value.checkingPendingId
            check(busyWith == null || busyWith == pendingId) {
                "Another plugin check is already in progress."
            }
            check(_state.value.installingPendingId == null) {
                "A plugin install is already in progress."
            }
            // A new check invalidates any earlier approval/dialog so a stale
            // approval can never be confirmed against a different package.
            approvedChecks.clear()
            _state.value = _state.value.copy(checkingPendingId = pendingId, activeDialog = null)
            found
        }

        var completedNormally = false
        try {
            val inspection = PluginPackageReader.inspectPackage(pending.packageFile)
            val verdict = PluginCompatibilityChecker.evaluate(inspection, host, aiInspector)
            val validInspection = inspection as? PluginPackageReader.PackageInspection.Valid
            val dialog = synchronized(lock) {
                ActivePluginCheckDialog(
                    pendingId = pendingId,
                    verdict = verdict,
                    packageSha256 = validInspection?.sha256 ?: pending.sha256,
                    source = pending.source,
                    existingVersion = verdict.pluginId?.let { id ->
                        installedItems.firstOrNull { it.pluginId == id }?.version
                    },
                    requiredCapabilities = validInspection?.manifest?.compatibility
                        ?.requiredCapabilities?.sorted().orEmpty(),
                    entryDescription = validInspection?.manifest?.entry?.let { entry ->
                        "${entry.kind.wireName}: ${entry.path}"
                    },
                )
            }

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
    fun confirmInstall(pendingId: String): InstalledPluginItem {
        synchronized(lock) {
            check(_state.value.installingPendingId == null) {
                "A plugin install is already in progress."
            }
            _state.value = _state.value.copy(installingPendingId = pendingId)
        }
        try {
            return confirmInstallLocked(pendingId)
        } finally {
            synchronized(lock) {
                if (_state.value.installingPendingId == pendingId) {
                    _state.value = _state.value.copy(installingPendingId = null)
                }
            }
        }
    }

    private fun confirmInstallLocked(pendingId: String): InstalledPluginItem = synchronized(lock) {
        check(!txJournalFile.exists()) {
            "Previous plugin install transaction has not been recovered yet. " +
                "Use the recovery action in plugin settings if this persists."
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

        val installTxId = UUID.randomUUID().toString()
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
            installTxId = installTxId,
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
            txId = installTxId,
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
            installingPendingId = pendingId,
            installRecoveryBlocked = installRecoveryBlocked,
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
        if (uninstallJournalFile.exists()) return false
        runCatching { runtimeStopper.onStopPlugin(pluginId) }
        val root = runCatching { installedDir.canonicalFile }.getOrNull() ?: return false
        val targetCanonical = runCatching { target.installDir.canonicalFile }.getOrNull() ?: return false
        if (!targetCanonical.path.startsWith(root.path + File.separator)) return false

        // Transactional order: journal -> rename aside -> persist registry ->
        // delete backup -> delete journal. Any failure before the registry
        // commit restores the directory; a crash is reconciled on startup.
        val backupDirName = "$UNINSTALL_BACKUP_PREFIX${UUID.randomUUID()}"
        val backupDir = File(installedDir, backupDirName)
        val journalJson = JSONObject().apply {
            put("pluginId", pluginId)
            put("backupDirName", backupDirName)
        }
        try {
            atomicWriteTextFile(uninstallJournalFile, journalJson.toString(2))
        } catch (_: Throwable) {
            return false
        }
        var movedAside = false
        if (targetCanonical.exists()) {
            movedAside = moveDirectoryAtomic(targetCanonical, backupDir)
            if (!movedAside) {
                runCatching { uninstallJournalFile.delete() }
                return false
            }
        }
        val nextInstalled = installedItems.filterNot { it.pluginId == pluginId }
        try {
            persistRegistrySnapshotLocked(
                sequenceValue = nextSequence,
                pendingSnapshot = pendingItems,
                installedSnapshot = nextInstalled,
            )
        } catch (_: Throwable) {
            if (movedAside) moveDirectoryAtomic(backupDir, targetCanonical)
            if (!backupDir.exists()) runCatching { uninstallJournalFile.delete() }
            return false
        }
        installedItems.clear()
        installedItems.addAll(nextInstalled)
        publishStateLocked()
        val backupCleaned = if (backupDir.exists()) {
            runCatching { backupDir.deleteRecursively() }.getOrDefault(false) || !backupDir.exists()
        } else {
            true
        }
        if (backupCleaned) runCatching { uninstallJournalFile.delete() }
        true
    }

    private fun recoverUninstallTransactionLocked(): Boolean {
        if (!uninstallJournalFile.exists()) return false
        val obj = runCatching {
            JSONObject(uninstallJournalFile.readText(Charsets.UTF_8))
        }.getOrNull() ?: return false
        val pluginId = obj.optString("pluginId", "").trim()
        val backupDirName = obj.optString("backupDirName", "").trim()
        if (!PluginFormat.isValidPluginId(pluginId)) return false
        if (!isSafeChildDirName(backupDirName) || !backupDirName.startsWith(UNINSTALL_BACKUP_PREFIX)) {
            return false
        }
        val targetDir = File(installedDir, pluginId)
        val backupDir = File(installedDir, backupDirName)
        val stillInstalled = installedItems.any { it.pluginId == pluginId }
        return if (stillInstalled) {
            // Registry never committed the uninstall: restore the directory.
            if (!targetDir.exists() && backupDir.exists()) {
                val restored = moveDirectoryAtomic(backupDir, targetDir)
                if (restored) runCatching { uninstallJournalFile.delete() }
                restored
            } else {
                if (!backupDir.exists()) runCatching { uninstallJournalFile.delete() }
                false
            }
        } else {
            // Registry committed: finish deleting the backup.
            val cleaned = if (backupDir.exists()) {
                runCatching { backupDir.deleteRecursively() }.getOrDefault(false) || !backupDir.exists()
            } else {
                true
            }
            if (cleaned) runCatching { uninstallJournalFile.delete() }
            false
        }
    }

    /**
     * Delete/reject a pending package. The registry (including a tombstone for
     * the file name) is persisted before the file is removed, so a failed file
     * deletion can never resurrect the package as pending on the next scan.
     */
    fun deletePending(pendingId: String): Boolean = synchronized(lock) {
        val target = pendingItems.firstOrNull { it.pendingId == pendingId } ?: return false
        val nextPending = pendingItems.filterNot { it.pendingId == pendingId }
        val fileName = target.packageFile.name
        val trackTombstone = isSafeChildDirName(fileName) &&
            PluginFormat.isSupportedFileName(fileName)
        if (trackTombstone) deletedPendingFileNames += fileName
        try {
            persistRegistrySnapshotLocked(
                sequenceValue = nextSequence,
                pendingSnapshot = nextPending,
                installedSnapshot = installedItems,
            )
        } catch (_: Throwable) {
            if (trackTombstone) deletedPendingFileNames -= fileName
            return false
        }
        pendingItems.clear()
        pendingItems.addAll(nextPending)
        approvedChecks.remove(pendingId)
        if (_state.value.activeDialog?.pendingId == pendingId) {
            _state.value = _state.value.copy(activeDialog = null)
        }
        publishStateLocked()
        if (deletePendingFileSafely(target.packageFile) && trackTombstone) {
            deletedPendingFileNames -= fileName
            runCatching { persistRegistryLocked() }
        }
        true
    }

    /**
     * Explicit user-driven repair for a corrupt install journal: the corrupt
     * journal is preserved under a quarantine name (backups are never deleted)
     * and installs are unblocked. Returns false when there is no corrupt journal.
     */
    fun repairCorruptInstallJournal(): Boolean = synchronized(lock) {
        if (uninstallJournalFile.exists()) {
            val uninstallObj = runCatching {
                JSONObject(uninstallJournalFile.readText(Charsets.UTF_8))
            }.getOrNull()
            val uninstallValid = uninstallObj != null &&
                PluginFormat.isValidPluginId(uninstallObj.optString("pluginId", "").trim()) &&
                isSafeChildDirName(uninstallObj.optString("backupDirName", "").trim())
            if (!uninstallValid) {
                val quarantine = File(baseDir, "uninstall-tx.corrupt-${clock()}.json")
                if (!uninstallJournalFile.renameTo(quarantine)) return false
                if (!txJournalFile.exists()) {
                    installRecoveryBlocked = false
                    publishStateLocked()
                    return true
                }
            }
        }
        if (!txJournalFile.exists()) return false
        val journal = runCatching {
            InstallTxJournal.fromJson(JSONObject(txJournalFile.readText(Charsets.UTF_8)))
        }.getOrNull()
        if (journal != null) return false
        val quarantine = File(baseDir, "install-tx.corrupt-${clock()}.json")
        if (!txJournalFile.renameTo(quarantine)) return false
        installRecoveryBlocked = false
        publishStateLocked()
        true
    }

    /** Retry startup recovery for a valid-but-unrecovered install journal. */
    fun retryInstallRecovery(): Boolean = synchronized(lock) {
        if (!txJournalFile.exists()) {
            installRecoveryBlocked = false
            publishStateLocked()
            return true
        }
        loadRegistryLocked()
        val restored = recoverInstallTransactionsLocked()
        if (restored) loadRegistryLocked()
        scanPendingDirectoryLocked()
        publishStateLocked()
        !txJournalFile.exists()
    }

    private fun pendingTotalBytesLocked(): Long =
        pendingItems.sumOf { runCatching { it.packageFile.length() }.getOrDefault(0L) }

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
        // Resolve the destination without ever silently dropping a different
        // package: an existing file is reused only when its SHA-256 matches;
        // a hash-prefix collision gets a longer unique name instead.
        var destFile = File(pendingDir, destName)
        if (destFile.exists()) {
            val existingSha = runCatching {
                PluginPackageReader.computeSha256(destFile)
            }.getOrNull()
            if (sha256 != null && existingSha == sha256) {
                tempFile.delete()
            } else {
                val stem = destName.dropLast(PluginFormat.EXTENSION_DOT.length)
                var attempt = 0
                do {
                    attempt++
                    val suffix = if (sha256 != null && attempt == 1) {
                        sha256.take(16)
                    } else {
                        UUID.randomUUID().toString().take(8)
                    }
                    destFile = File(pendingDir, "$stem-$suffix${PluginFormat.EXTENSION_DOT}")
                } while (destFile.exists())
                if (!tempFile.renameTo(destFile)) {
                    tempFile.copyTo(destFile, overwrite = false)
                    tempFile.delete()
                }
            }
        } else if (!tempFile.renameTo(destFile)) {
            tempFile.copyTo(destFile, overwrite = false)
            tempFile.delete()
        }

        val item = buildPendingItem(destFile, displayFileName, source, sha256)
        synchronized(lock) {
            if (pendingItems.size >= MAX_PENDING_ITEMS ||
                pendingTotalBytesLocked() > MAX_PENDING_TOTAL_BYTES
            ) {
                // Quota filled while importing: do not keep the extra package.
                val alreadyTracked = pendingItems.any {
                    it.packageFile.canonicalPath == destFile.canonicalPath
                }
                if (!alreadyTracked) {
                    runCatching { destFile.delete() }
                    return null
                }
            }
            deletedPendingFileNames -= destFile.name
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
        // Clean crash-leftover import temp files (never one being written now).
        pendingDir.listFiles()?.forEach { child ->
            if (child.isFile && child.name.startsWith(".import-") &&
                child.name.endsWith(".tmp") && child.name !in activeImportTempNames
            ) {
                runCatching { child.delete() }
            }
        }
        pendingItems.removeAll { !it.packageFile.isFile }
        val knownPaths = pendingItems.map { it.packageFile.canonicalPath }.toMutableSet()
        val files = pendingDir.listFiles()
            ?.filter { it.isFile && PluginFormat.isSupportedFileName(it.name) }
            ?.sortedBy { it.lastModified() }
            .orEmpty()

        for (file in files) {
            if (file.name in deletedPendingFileNames) {
                // Tombstoned by deletePending: retry removal, never resurrect.
                if (deletePendingFileSafely(file)) {
                    deletedPendingFileNames -= file.name
                }
                continue
            }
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
        deletedPendingFileNames.clear()
        val deletedArr = obj.optJSONArray("deletedPendingFiles") ?: JSONArray()
        for (i in 0 until deletedArr.length()) {
            val name = deletedArr.optString(i, "").trim()
            if (isSafeChildDirName(name) && PluginFormat.isSupportedFileName(name)) {
                deletedPendingFileNames += name
            }
        }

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
                installTxId = row.optString("installTxId", "").takeIf { it.isNotBlank() },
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
                installRecoveryBlocked = true
            } else {
                activeStagingName = journal.stagingDirName
                activeBackupName = journal.backupDirName

                val targetDir = File(installedDir, journal.targetDirName)
                val stagingDir = File(installedDir, journal.stagingDirName)
                val backupDir = journal.backupDirName?.let { File(installedDir, it) }
                val registryCommitted = installedItems.any { item ->
                    item.pluginId == journal.pluginId && if (journal.txId != null) {
                        // Strong identity: the exact transaction that committed.
                        item.installTxId == journal.txId
                    } else {
                        // Legacy journals without a txId fall back to version+time.
                        item.installedAtMs == journal.installedAtMs &&
                            item.version == journal.newVersion
                    }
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
                    installRecoveryBlocked = false
                } else {
                    // Recovery failed: preserve journal and backups for safe manual/next-boot recovery.
                    preserveBackups = true
                    installRecoveryBlocked = true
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
                "deletedPendingFiles",
                JSONArray().apply { deletedPendingFileNames.sorted().forEach { put(it) } },
            )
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
                                if (ins.installTxId != null) put("installTxId", ins.installTxId)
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
            installRecoveryBlocked = installRecoveryBlocked,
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
        internal const val UNINSTALL_JOURNAL_FILE_NAME = "uninstall-tx.json"
        internal const val STAGING_PREFIX = ".staging-"
        internal const val BACKUP_PREFIX = ".backup-"
        internal const val UNINSTALL_BACKUP_PREFIX = ".uninstall-backup-"
        internal const val MAX_PENDING_ITEMS = 20
        internal const val MAX_PENDING_TOTAL_BYTES = 128L * 1024L * 1024L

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
