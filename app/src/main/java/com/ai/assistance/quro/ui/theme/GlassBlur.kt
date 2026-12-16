package com.ai.assistance.quro.ui.theme

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.PowerManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import dev.chrisbanes.haze.HazeStyle
import dev.chrisbanes.haze.HazeTint
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * [T-glass-blur] 真模糊（毛玻璃背后的内容糊开，照 Codex Host 的 backdrop-filter）。
 *
 * - 只在 Android 12 及以上开（RenderEffect）；「自动」时低内存机、省电模式也不开，
 *   退回原来的假玻璃（半透明 + 细描边 + 高光），不掉帧。
 * - 设置 → 外观 →「玻璃效果：自动 / 开 / 关」，存在外观设置里，改了立刻生效。
 * - 只是外观，不碰数据。
 */
object GlassBlurPrefs {
    const val KEY = "glass_blur_mode" // 0 = 自动, 1 = 开, 2 = 关
    private const val PREFS = "appearance_prefs"

    private val _mode = MutableStateFlow<GlassBlurMode?>(null)

    fun mode(context: Context): StateFlow<GlassBlurMode?> {
        if (_mode.value == null) {
            _mode.value = fromInt(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt(KEY, 0))
        }
        return _mode.asStateFlow()
    }

    fun set(context: Context, mode: GlassBlurMode) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putInt(KEY, toInt(mode)).apply()
        _mode.value = mode
    }

    fun fromInt(v: Int): GlassBlurMode = when (v) {
        1 -> GlassBlurMode.ON
        2 -> GlassBlurMode.OFF
        else -> GlassBlurMode.AUTO
    }

    fun toInt(m: GlassBlurMode): Int = when (m) {
        GlassBlurMode.AUTO -> 0
        GlassBlurMode.ON -> 1
        GlassBlurMode.OFF -> 2
    }
}

/** 这台机器现在要不要开真模糊。 */
@Composable
fun rememberGlassBlurEnabled(): Boolean {
    val context = LocalContext.current
    val app = context.applicationContext
    val flow = remember { GlassBlurPrefs.mode(app) }
    val mode by flow.collectAsState()
    val lowRam = remember {
        (app.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager)?.isLowRamDevice == true
    }
    val powerSave = remember(mode) {
        (app.getSystemService(Context.POWER_SERVICE) as? PowerManager)?.isPowerSaveMode == true
    }
    return GlassBlurPolicy.enabled(Build.VERSION.SDK_INT, lowRam, powerSave, mode ?: GlassBlurMode.AUTO)
}

/** 抽屉、菜单这类大面板：背后糊 40，盖一层页面色（数值照 Codex Host）。 */
object GlassHazeStyles {
    fun panel(dark: Boolean): HazeStyle {
        val page = if (dark) GlassTokens.PageDark else GlassTokens.PageLight
        return HazeStyle(
            backgroundColor = page,
            tint = HazeTint(page.copy(alpha = if (dark) 0.70f else 0.64f)),
            blurRadius = 40.dp,
            noiseFactor = 0f,
            fallbackTint = HazeTint(page),
        )
    }

    /**
     * 顶栏那层渐隐薄纱底下的模糊：只糊 10（Codex Host 顶栏按钮 blur 8–10px），
     * 不另加颜色，颜色交给原来那层渐变；配合 HazeProgressive 从上往下变淡。
     */
    fun fade(dark: Boolean): HazeStyle {
        val page = if (dark) GlassTokens.PageDark else GlassTokens.PageLight
        return HazeStyle(
            backgroundColor = page,
            tint = HazeTint(Color.Transparent),
            blurRadius = 10.dp,
            noiseFactor = 0f,
            fallbackTint = HazeTint(Color.Transparent),
        )
    }

    /** 顶栏、输入框这类小玻璃：糊 24，盖得更薄。 */
    fun chrome(dark: Boolean): HazeStyle {
        val fill = if (dark) Color(0xFF24262C) else Color.White
        return HazeStyle(
            backgroundColor = if (dark) GlassTokens.PageDark else GlassTokens.PageLight,
            tint = HazeTint(fill.copy(alpha = if (dark) 0.62f else 0.60f)),
            blurRadius = 24.dp,
            noiseFactor = 0f,
            fallbackTint = HazeTint(fill.copy(alpha = if (dark) 0.78f else 0.84f)),
        )
    }
}
