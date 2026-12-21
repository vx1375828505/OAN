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
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.core.content.ContextCompat
import com.ai.assistance.quro.R
import com.ai.assistance.quro.power.PowerOptimizationManager
import com.ai.assistance.quro.scheduled.ScheduledTaskStore
import com.ai.assistance.quro.ui.components.MinisAlertDialog

/**
 * Special OS-level settings that cannot be requested via `RequestMultiplePermissions`
 * and are only surfaced at startup when the user actually uses the corresponding feature.
 */
enum class StartupSystemSettingKind {
    /** API 30+: MANAGE_EXTERNAL_STORAGE when user already has mounted novel workspace folders. */
    ALL_FILES_ACCESS,

    /** API 31+: SCHEDULE_EXACT_ALARM when user has at least one enabled scheduled task. */
    EXACT_ALARM,

    /** API 23+: Battery-optimization exemption when user has at least one enabled scheduled task. */
    BATTERY_OPTIMIZATION,
}

/**
 * [T-codex-host-mobile-ui] Centralized, non-blocking startup permission & system-setting policy.
 *
 * Full audit of AndroidManifest permissions:
 * 1. Startup runtime permissions (purpose-scoped by Android SDK):
 *    - API 33+: POST_NOTIFICATIONS (background agent / scheduled task completion alerts)
 *    - API 30-32: READ_EXTERNAL_STORAGE (reading mounted novel workspace folders)
 *    - API <=29: READ_EXTERNAL_STORAGE + WRITE_EXTERNAL_STORAGE (reading & saving novel drafts)
 * 2. Conditional startup OS settings (non-blocking guidance dialog ONLY when feature is active):
 *    - ALL_FILES_ACCESS (API 30+, only if mounted folders exist)
 *    - EXACT_ALARM (API 31+, only if enabled scheduled tasks exist)
 *    - BATTERY_OPTIMIZATION (API 23+, only if enabled scheduled tasks exist)
 * 3. Strictly on-demand only (NEVER requested at startup):
 *    - CAMERA, RECORD_AUDIO, READ_MEDIA_IMAGES, READ/WRITE_CALENDAR, READ/WRITE_CONTACTS,
 *      ACCESS_FINE/COARSE_LOCATION, SYSTEM_ALERT_WINDOW, Accessibility, Shizuku.
 *
 * Already-granted OR previously-prompted/dismissed items are skipped, and refusal
 * never blocks entering the Chat home screen.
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

    fun loadAlreadyPrompted(context: Context): Set<String> =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getStringSet(KEY_PROMPTED_PERMISSIONS, emptySet())
            ?.toSet()
            ?: emptySet()

    fun markPrompted(context: Context, permissions: Collection<String>) {
        if (permissions.isEmpty()) return
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val merged = loadAlreadyPrompted(context) + permissions
        prefs.edit().putStringSet(KEY_PROMPTED_PERMISSIONS, merged).apply()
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

/**
 * Mounts inside [com.ai.assistance.quro.MainActivity] alongside [com.ai.assistance.quro.ui.navigation.AppNavigation].
 * Handles runtime permissions and conditional active-feature OS settings once per launch
 * without ever blocking entry into the Chat home screen.
 */
@Composable
fun StartupPermissionHost() {
    val context = LocalContext.current
    var pendingSetting by remember { mutableStateOf<StartupSystemSettingKind?>(null) }

    val launcher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions(),
    ) { _ ->
        // Non-blocking by design: whether granted or denied, user stays in Chat home.
    }

    LaunchedEffect(Unit) {
        // 1. Runtime permissions required by SDK level
        val required = StartupPermissionPolicy.requiredRuntimePermissions(Build.VERSION.SDK_INT)
        val granted = required.filter { perm ->
            ContextCompat.checkSelfPermission(context, perm) == PackageManager.PERMISSION_GRANTED
        }.toSet()
        val alreadyPrompted = StartupPermissionPolicy.loadAlreadyPrompted(context)
        val missingRuntime = StartupPermissionPolicy.computeMissingPermissions(
            sdkInt = Build.VERSION_CODES.SDK_INT,
            grantedPermissions = granted,
            alreadyPrompted = alreadyPrompted,
        )
        if (missingRuntime.isNotEmpty()) {
            StartupPermissionPolicy.markPrompted(context, missingRuntime)
            launcher.launch(missingRuntime.toTypedArray())
            return@LaunchedEffect
        }

        // 2. Conditional OS settings only when the corresponding feature is actively configured
        val hasMountedFolders = runCatching {
            context.contentResolver.persistedUriPermissions.isNotEmpty()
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

        val missingSettings = StartupPermissionPolicy.computeMissingSystemSettings(
            sdkInt = Build.VERSION.SDK_INT,
            hasMountedFolders = hasMountedFolders,
            hasAllFilesAccess = hasAllFilesAccess,
            hasEnabledScheduledTasks = hasEnabledScheduledTasks,
            canScheduleExactAlarms = canScheduleExactAlarms,
            isIgnoringBatteryOptimizations = isIgnoringBattery,
            alreadyDismissed = StartupPermissionPolicy.loadDismissedSettings(context),
        )
        pendingSetting = missingSettings.firstOrNull()
    }

    val settingToPrompt = pendingSetting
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
                pendingSetting = null
            },
            title = stringResource(titleRes),
            text = stringResource(bodyRes),
            confirmText = stringResource(R.string.startup_perm_open_settings),
            dismissText = stringResource(R.string.startup_perm_not_now),
            onConfirm = {
                StartupPermissionPolicy.markSettingDismissed(context, settingToPrompt)
                pendingSetting = null
                openStartupSystemSetting(context, settingToPrompt)
            },
            onDismiss = {
                StartupPermissionPolicy.markSettingDismissed(context, settingToPrompt)
                pendingSetting = null
            },
        )
    }
}

private fun openStartupSystemSetting(context: Context, kind: StartupSystemSettingKind) {
    val pkgUri = Uri.parse("package:${context.packageName}")
    when (kind) {
        StartupSystemSettingKind.ALL_FILES_ACCESS -> {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val direct = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, pkgUri)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                val fallback = Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                runCatching { context.startActivity(direct) }
                    .onFailure { runCatching { context.startActivity(fallback) } }
            }
        }
        StartupSystemSettingKind.EXACT_ALARM -> {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val direct = Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, pkgUri)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                runCatching { context.startActivity(direct) }
            }
        }
        StartupSystemSettingKind.BATTERY_OPTIMIZATION -> {
            val activity = context.findActivity()
            if (activity != null) {
                PowerOptimizationManager.requestBatteryOptimizationExemption(activity)
            } else {
                val intent = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                runCatching { context.startActivity(intent) }
            }
        }
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
