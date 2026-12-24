package com.ai.assistance.quro.ui.permissions

import android.Manifest
import android.app.Activity
import android.app.AlarmManager
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.res.stringResource
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.ai.assistance.quro.R
import com.ai.assistance.quro.data.MountedFoldersStore
import com.ai.assistance.quro.power.PowerOptimizationManager
import com.ai.assistance.quro.scheduled.ScheduledTaskStore
import com.ai.assistance.quro.ui.components.MinisAlertDialog

/**
 * Special OS-level settings that cannot be requested via `RequestMultiplePermissions`
 * and are only surfaced at startup when the user actually uses the corresponding feature.
 */
enum class StartupSystemSettingKind {
    /** API 30+: MANAGE_EXTERNAL_STORAGE when user has mounted local POSIX folders in MountedFoldersStore. */
    ALL_FILES_ACCESS,

    /** API 31+: SCHEDULE_EXACT_ALARM when user has at least one enabled scheduled task. */
    EXACT_ALARM,

    /** API 23+: Battery-optimization exemption when user has at least one enabled scheduled task. */
    BATTERY_OPTIMIZATION,
}

/**
 * Result of attempting to open an OS settings screen from the startup permission dialog.
 * Distinguishes a successful launch from a failed launch so open failures never permanently
 * dismiss the setting or stall waiting for a non-existent `ON_RESUME` return.
 */
data class StartupSettingOpenOutcome(
    val shouldPersistDismissed: Boolean,
    val remainingQueue: List<StartupSystemSettingKind>,
    val shouldAwaitResume: Boolean,
    val showOpenFailedHint: Boolean,
)

/**
 * [T-codex-host-mobile-ui] Centralized, non-blocking startup permission & system-setting policy.
 *
 * Full audit of AndroidManifest permissions:
 * 1. Startup runtime permissions (purpose-scoped by Android SDK):
 *    - API 33+: POST_NOTIFICATIONS (background agent / scheduled task completion alerts)
 *    - API 30-32: READ_EXTERNAL_STORAGE (reading mounted novel workspace folders)
 *    - API <=29: READ_EXTERNAL_STORAGE + WRITE_EXTERNAL_STORAGE (reading & saving novel drafts)
 * 2. Conditional startup OS settings (non-blocking guidance dialog ONLY when feature is active):
 *    - ALL_FILES_ACCESS (API 30+, only if MountedFoldersStore has a resolved local POSIX host path)
 *    - EXACT_ALARM (API 31+, only if enabled scheduled tasks exist)
 *    - BATTERY_OPTIMIZATION (API 23+, only if enabled scheduled tasks exist)
 * 3. Strictly on-demand only (NEVER requested at startup):
 *    - CAMERA, RECORD_AUDIO, READ_MEDIA_IMAGES, READ/WRITE_CALENDAR, READ/WRITE_CONTACTS,
 *      ACCESS_FINE/COARSE_LOCATION, SYSTEM_ALERT_WINDOW, Accessibility, Shizuku.
 *
 * Same-launch chaining: when runtime permissions are requested on launch, conditional OS settings
 * are evaluated and queued in the runtime permission callback on the same launch (never dropped).
 * Multiple missing OS settings are presented sequentially via a queue; declining or returning
 * from OS Settings marks the setting dismissed so it never re-prompts and never blocks Chat home.
 */
object StartupPermissionPolicy {

    internal const val PREFS_NAME = "oao_startup_permissions"
    internal const val KEY_PROMPTED_PERMISSIONS = "prompted_permissions"
    internal const val KEY_DISMISSED_SETTINGS = "dismissed_system_settings"

    /** Permissions audited as strictly on-demand and forbidden from startup prompts. */
    val ON_DEMAND_ONLY_PERMISSIONS: Set<String> = setOf(
        Manifest.permission.CAMERA,
        Manifest.permission.RECORD_AUDIO,
        Manifest.permission.READ_MEDIA_IMAGES,
        Manifest.permission.READ_CALENDAR,
        Manifest.permission.WRITE_CALENDAR,
        Manifest.permission.READ_CONTACTS,
        Manifest.permission.WRITE_CONTACTS,
        Manifest.permission.ACCESS_FINE_LOCATION,
        Manifest.permission.ACCESS_COARSE_LOCATION,
        Manifest.permission.SYSTEM_ALERT_WINDOW,
    )

    /**
     * Pure decision helper returning startup runtime permissions for [sdkInt].
     */
    fun requiredRuntimePermissions(sdkInt: Int): List<String> {
        val required = mutableListOf<String>()
        if (sdkInt >= Build.VERSION_CODES.TIRAMISU) {
            required += Manifest.permission.POST_NOTIFICATIONS
        } else {
            required += Manifest.permission.READ_EXTERNAL_STORAGE
            if (sdkInt <= Build.VERSION_CODES.Q) {
                required += Manifest.permission.WRITE_EXTERNAL_STORAGE
            }
        }
        return required
    }

    /**
     * Returns only the required runtime permissions that are neither already granted
     * nor previously prompted on startup.
     */
    fun computeMissingPermissions(
        sdkInt: Int,
        grantedPermissions: Set<String>,
        alreadyPrompted: Set<String>,
    ): List<String> = requiredRuntimePermissions(sdkInt)
        .filter { perm -> perm !in grantedPermissions && perm !in alreadyPrompted }

    /**
     * Permissions to persist as "prompted" once the system dialog result arrives.
     * Only permissions present in [result] were actually presented and decided
     * (granted or denied); a launch failure, a process kill before the dialog, or
     * an interrupted request (empty result) must not suppress a future prompt.
     */
    fun promptedPermissionsAfterResult(
        requested: Collection<String>,
        result: Map<String, Boolean>,
    ): Set<String> = requested.filter { it in result }.toSet()

    /**
     * All Files Access (`MANAGE_EXTERNAL_STORAGE`) is only genuinely required when
     * [MountedFoldersStore] contains at least one entry backed by a real local POSIX
     * host path (needed for PRoot native bind-mount access). Unrelated SAF URIs or
     * unresolved cloud-provider entries must not trigger the prompt.
     */
    fun needsAllFilesAccessForMounts(resolvedHostPaths: Collection<String?>): Boolean =
        resolvedHostPaths.any { !it.isNullOrBlank() }

    /**
     * Returns missing OS-level settings that are genuinely needed by currently active
     * features and have not been dismissed by the user before.
     */
    fun computeMissingSystemSettings(
        sdkInt: Int,
        hasMountedFolders: Boolean,
        hasAllFilesAccess: Boolean,
        hasEnabledScheduledTasks: Boolean,
        canScheduleExactAlarms: Boolean,
        isIgnoringBatteryOptimizations: Boolean,
        alreadyDismissed: Set<StartupSystemSettingKind>,
    ): List<StartupSystemSettingKind> {
        val missing = mutableListOf<StartupSystemSettingKind>()
        if (sdkInt >= Build.VERSION_CODES.R && hasMountedFolders && !hasAllFilesAccess) {
            missing += StartupSystemSettingKind.ALL_FILES_ACCESS
        }
        if (sdkInt >= Build.VERSION_CODES.S && hasEnabledScheduledTasks && !canScheduleExactAlarms) {
            missing += StartupSystemSettingKind.EXACT_ALARM
        }
        if (sdkInt >= Build.VERSION_CODES.M && hasEnabledScheduledTasks && !isIgnoringBatteryOptimizations) {
            missing += StartupSystemSettingKind.BATTERY_OPTIMIZATION
        }
        return missing.filter { it !in alreadyDismissed }
    }

    /** Returns the head of the pending OS-setting queue, or null when finished. */
    fun nextSystemSetting(queue: List<StartupSystemSettingKind>): StartupSystemSettingKind? =
        queue.firstOrNull()

    /** Removes [handled] from [queue] after user confirmation or dismissal. */
    fun advanceAfterSettingAction(
        queue: List<StartupSystemSettingKind>,
        handled: StartupSystemSettingKind,
    ): List<StartupSystemSettingKind> = queue.filterNot { it == handled }

    /**
     * Filters [remaining] against live [stillMissing] settings when returning from
     * an OS settings screen so already-satisfied or dismissed items are skipped.
     */
    fun reconcileQueueOnResume(
        remaining: List<StartupSystemSettingKind>,
        stillMissing: Set<StartupSystemSettingKind>,
    ): List<StartupSystemSettingKind> = remaining.filter { it in stillMissing }

    /**
     * Resolves state transitions after attempting to launch OS settings for [handled].
     * - When [launched] is true: persists dismissal, pops [handled] from [queue], and awaits
     *   `ON_RESUME` if more settings remain in [queue].
     * - When [launched] is false: does NOT persist dismissal (distinct from explicit "Not now"),
     *   still pops [handled] from this launch's [queue] so it neither blocks Chat home nor
     *   immediately re-prompts on the same launch, does NOT wait for `ON_RESUME`, and signals
     *   a non-blocking user hint.
     */
    fun resolveSettingOpenOutcome(
        queue: List<StartupSystemSettingKind>,
        handled: StartupSystemSettingKind,
        launched: Boolean,
    ): StartupSettingOpenOutcome {
        val remaining = advanceAfterSettingAction(queue, handled)
        return if (launched) {
            StartupSettingOpenOutcome(
                shouldPersistDismissed = true,
                remainingQueue = remaining,
                shouldAwaitResume = remaining.isNotEmpty(),
                showOpenFailedHint = false,
            )
        } else {
            StartupSettingOpenOutcome(
                shouldPersistDismissed = false,
                remainingQueue = remaining,
                shouldAwaitResume = false,
                showOpenFailedHint = true,
            )
        }
    }

    fun loadAlreadyPrompted(context: Context): Set<String> =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getStringSet(KEY_PROMPTED_PERMISSIONS, emptySet())
            ?.toSet()
            ?: emptySet()

    fun markPrompted(context: Context, permissions: Collection<String>) {
        if (permissions.isEmpty()) return
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val merged = loadAlreadyPrompted(context) + permissions
        // commit(): called from the permission-result callback; persist the
        // decision synchronously so a kill right after denial cannot re-prompt.
        prefs.edit().putStringSet(KEY_PROMPTED_PERMISSIONS, merged).commit()
    }

    fun loadDismissedSettings(context: Context): Set<StartupSystemSettingKind> =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getStringSet(KEY_DISMISSED_SETTINGS, emptySet())
            ?.mapNotNull { runCatching { StartupSystemSettingKind.valueOf(it) }.getOrNull() }
            ?.toSet()
            ?: emptySet()

    fun markSettingDismissed(context: Context, kind: StartupSystemSettingKind) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val merged = loadDismissedSettings(context).map { it.name }.toSet() + kind.name
        prefs.edit().putStringSet(KEY_DISMISSED_SETTINGS, merged).apply()
    }
}

private fun evaluateMissingStartupSystemSettings(context: Context): List<StartupSystemSettingKind> {
    val hasMountedFolders = runCatching {
        StartupPermissionPolicy.needsAllFilesAccessForMounts(
            MountedFoldersStore(context).entries.value.map { it.resolvedHostPath },
        )
    }.getOrDefault(false)
    val hasAllFilesAccess = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        runCatching { Environment.isExternalStorageManager() }.getOrDefault(true)
    } else true
    val hasEnabledScheduledTasks = runCatching {
        ScheduledTaskStore(context).all().any { it.enabled }
    }.getOrDefault(false)
    val canScheduleExactAlarms = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
        am?.canScheduleExactAlarms() ?: true
    } else true
    val isIgnoringBattery = PowerOptimizationManager.isIgnoringBatteryOptimizations(context)

    return StartupPermissionPolicy.computeMissingSystemSettings(
        sdkInt = Build.VERSION.SDK_INT,
        hasMountedFolders = hasMountedFolders,
        hasAllFilesAccess = hasAllFilesAccess,
        hasEnabledScheduledTasks = hasEnabledScheduledTasks,
        canScheduleExactAlarms = canScheduleExactAlarms,
        isIgnoringBatteryOptimizations = isIgnoringBattery,
        alreadyDismissed = StartupPermissionPolicy.loadDismissedSettings(context),
    )
}

/**
 * Mounts inside [com.ai.assistance.quro.MainActivity] alongside [com.ai.assistance.quro.ui.navigation.AppNavigation].
 * Handles runtime permissions and conditional active-feature OS settings once per launch
 * (chaining OS settings on the same launch after runtime permissions finish, and stepping
 * sequentially through multiple missing OS settings) without ever blocking entry into
 * the Chat home screen.
 */
@Composable
fun StartupPermissionHost() {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var pendingQueue by remember { mutableStateOf<List<StartupSystemSettingKind>>(emptyList()) }
    var awaitingSettingsReturn by remember { mutableStateOf(false) }
    var settingsChainedThisLaunch by remember { mutableStateOf(false) }
    var pendingRuntimePermissions by remember { mutableStateOf<List<String>>(emptyList()) }

    fun enqueueMissingSettingsOnce() {
        if (settingsChainedThisLaunch) return
        settingsChainedThisLaunch = true
        pendingQueue = evaluateMissingStartupSystemSettings(context)
    }

    val launcher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions(),
    ) { result ->
        // Record "prompted" only now that the system dialog actually returned a
        // decision; marking before launch permanently suppressed the request if
        // the process died or the launcher failed before the dialog appeared.
        StartupPermissionPolicy.markPrompted(
            context,
            StartupPermissionPolicy.promptedPermissionsAfterResult(
                requested = pendingRuntimePermissions,
                result = result,
            ),
        )
        pendingRuntimePermissions = emptyList()
        // Non-blocking by design: whether granted or denied, user stays in Chat home,
        // and any active-feature OS settings are chained cleanly on this same launch.
        enqueueMissingSettingsOnce()
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME && awaitingSettingsReturn) {
                awaitingSettingsReturn = false
                if (pendingQueue.isNotEmpty()) {
                    val stillMissing = evaluateMissingStartupSystemSettings(context).toSet()
                    pendingQueue = StartupPermissionPolicy.reconcileQueueOnResume(
                        remaining = pendingQueue,
                        stillMissing = stillMissing,
                    )
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(Unit) {
        // 1. Runtime permissions required by SDK level
        val required = StartupPermissionPolicy.requiredRuntimePermissions(Build.VERSION.SDK_INT)
        val granted = required.filter { perm ->
            ContextCompat.checkSelfPermission(context, perm) == PackageManager.PERMISSION_GRANTED
        }.toSet()
        val alreadyPrompted = StartupPermissionPolicy.loadAlreadyPrompted(context)
        val missingRuntime = StartupPermissionPolicy.computeMissingPermissions(
            sdkInt = Build.VERSION.SDK_INT,
            grantedPermissions = granted,
            alreadyPrompted = alreadyPrompted,
        )
        if (missingRuntime.isNotEmpty()) {
            pendingRuntimePermissions = missingRuntime
            try {
                launcher.launch(missingRuntime.toTypedArray())
            } catch (e: Exception) {
                // Dialog never appeared: do not record prompted (next launch may
                // retry), and do not block startup or drop OS-setting chaining.
                pendingRuntimePermissions = emptyList()
                enqueueMissingSettingsOnce()
            }
        } else {
            // 2. No runtime prompt needed — evaluate conditional OS settings immediately
            enqueueMissingSettingsOnce()
        }
    }

    val settingToPrompt = if (awaitingSettingsReturn) {
        null
    } else {
        StartupPermissionPolicy.nextSystemSetting(pendingQueue)
    }
    if (settingToPrompt != null) {
        val (titleRes, bodyRes) = when (settingToPrompt) {
            StartupSystemSettingKind.ALL_FILES_ACCESS ->
                R.string.startup_perm_all_files_title to R.string.startup_perm_all_files_body
            StartupSystemSettingKind.EXACT_ALARM ->
                R.string.startup_perm_exact_alarm_title to R.string.startup_perm_exact_alarm_body
            StartupSystemSettingKind.BATTERY_OPTIMIZATION ->
                R.string.startup_perm_battery_title to R.string.startup_perm_battery_body
        }
        MinisAlertDialog(
            onDismissRequest = {
                StartupPermissionPolicy.markSettingDismissed(context, settingToPrompt)
                pendingQueue = StartupPermissionPolicy.advanceAfterSettingAction(pendingQueue, settingToPrompt)
            },
            title = stringResource(titleRes),
            text = stringResource(bodyRes),
            confirmText = stringResource(R.string.startup_perm_open_settings),
            dismissText = stringResource(R.string.startup_perm_not_now),
            onConfirm = {
                val launched = openStartupSystemSetting(context, settingToPrompt)
                val outcome = StartupPermissionPolicy.resolveSettingOpenOutcome(
                    queue = pendingQueue,
                    handled = settingToPrompt,
                    launched = launched,
                )
                if (outcome.shouldPersistDismissed) {
                    StartupPermissionPolicy.markSettingDismissed(context, settingToPrompt)
                }
                pendingQueue = outcome.remainingQueue
                awaitingSettingsReturn = outcome.shouldAwaitResume
                if (outcome.showOpenFailedHint) {
                    Toast.makeText(
                        context,
                        R.string.startup_perm_open_settings_failed,
                        Toast.LENGTH_SHORT,
                    ).show()
                }
            },
            onDismiss = {
                StartupPermissionPolicy.markSettingDismissed(context, settingToPrompt)
                pendingQueue = StartupPermissionPolicy.advanceAfterSettingAction(pendingQueue, settingToPrompt)
            },
        )
    }
}

private fun openStartupSystemSetting(context: Context, kind: StartupSystemSettingKind): Boolean {
    val pkgUri = Uri.parse("package:${context.packageName}")
    return when (kind) {
        StartupSystemSettingKind.ALL_FILES_ACCESS -> {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val direct = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, pkgUri)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                val fallback = Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                runCatching { context.startActivity(direct); true }
                    .getOrElse {
                        runCatching { context.startActivity(fallback); true }.getOrDefault(false)
                    }
            } else false
        }
        StartupSystemSettingKind.EXACT_ALARM -> {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val direct = Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, pkgUri)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                runCatching { context.startActivity(direct); true }.getOrDefault(false)
            } else false
        }
        StartupSystemSettingKind.BATTERY_OPTIMIZATION -> {
            val activity = context.findActivity()
            if (activity != null) {
                runCatching {
                    PowerOptimizationManager.requestBatteryOptimizationExemption(activity)
                }.getOrDefault(false)
            } else {
                val intent = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                runCatching { context.startActivity(intent); true }.getOrDefault(false)
            }
        }
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
