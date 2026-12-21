package com.ai.assistance.quro.ui.permissions

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat

/**
 * [T-codex-host-mobile-ui] Centralized, non-blocking startup permission check.
 *
 * Checks only the Android runtime permissions genuinely required on launch
 * (currently `POST_NOTIFICATIONS` on Android 13+ for background agent and
 * scheduled-task alerts). Already-granted or previously-prompted permissions
 * are skipped, and denial never blocks entering the Chat home screen.
 */
object StartupPermissionPolicy {

    internal const val PREFS_NAME = "oao_startup_permissions"
    internal const val KEY_PROMPTED_PERMISSIONS = "prompted_permissions"

    /**
     * Pure decision helper so unit tests can verify exact SDK and state gating
     * without requiring an Android runtime.
     */
    fun requiredRuntimePermissions(sdkInt: Int): List<String> {
        val required = mutableListOf<String>()
        if (sdkInt >= Build.VERSION_CODES.TIRAMISU) {
            required += Manifest.permission.POST_NOTIFICATIONS
        }
        return required
    }

    /**
     * Returns only the required permissions that are neither already granted nor
     * previously prompted on startup.
     */
    fun computeMissingPermissions(
        sdkInt: Int,
        grantedPermissions: Set<String>,
        alreadyPrompted: Set<String>,
    ): List<String> = requiredRuntimePermissions(sdkInt)
        .filter { perm -> perm !in grantedPermissions && perm !in alreadyPrompted }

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
}

/**
 * Mounts inside [com.ai.assistance.quro.MainActivity] alongside [com.ai.assistance.quro.ui.navigation.AppNavigation].
 * Fires once per launch for missing required permissions and never blocks the home screen.
 */
@Composable
fun StartupPermissionHost() {
    val context = LocalContext.current
    val launcher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions(),
    ) { _ ->
        // Non-blocking by design: whether granted or denied, user stays in Chat home.
    }

    LaunchedEffect(Unit) {
        val required = StartupPermissionPolicy.requiredRuntimePermissions(Build.VERSION.SDK_INT)
        if (required.isEmpty()) return@LaunchedEffect

        val granted = required.filter { perm ->
            ContextCompat.checkSelfPermission(context, perm) == PackageManager.PERMISSION_GRANTED
        }.toSet()
        val alreadyPrompted = StartupPermissionPolicy.loadAlreadyPrompted(context)
        val missing = StartupPermissionPolicy.computeMissingPermissions(
            sdkInt = Build.VERSION.SDK_INT,
            grantedPermissions = granted,
            alreadyPrompted = alreadyPrompted,
        )
        if (missing.isNotEmpty()) {
            StartupPermissionPolicy.markPrompted(context, missing)
            launcher.launch(missing.toTypedArray())
        }
    }
}
