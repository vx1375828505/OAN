package com.ai.assistance.quro.ui.novel

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.ai.assistance.quro.ui.chat.TaskCardFrame
import java.io.File
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode

/** Render production components with isolated test input, never user session text. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE, application = android.app.Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class InteractionCaptureTest {
    @Test fun taskExpansionAndCountChange() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            val activity = controller.get()
            val expanded = mutableStateOf(false)
            val dark = mutableStateOf(false)
            activity.setContent {
                MaterialTheme(colorScheme = if (dark.value) darkColorScheme() else lightColorScheme()) {
                    Surface {
                        Column(Modifier.width(320.dp).padding(12.dp)) {
                            TaskCardFrame(
                                accent = MaterialTheme.colorScheme.primary,
                                onClick = { expanded.value = !expanded.value },
                                onClickLabel = null,
                                expandsInPlace = true,
                                icon = { Text("1") },
                                below = if (expanded.value) {
                                    { Text("Chapter 2   ·   Revision notes") }
                                } else null,
                            ) {
                                Text("Chapter review")
                                CountRoll(if (expanded.value) "1,024 tokens" else "987 tokens") { Text(it) }
                            }
                        }
                    }
                }
            }
            val root = activity.findViewById<android.view.ViewGroup>(android.R.id.content)
            val view = root.getChildAt(0)
            val dir = File("build/reports/tests/native-motion").apply { mkdirs() }
            fun capture(name: String): Bitmap {
                shadowOf(Looper.getMainLooper()).idleFor(500, TimeUnit.MILLISECONDS)
                val width = (320 * activity.resources.displayMetrics.density).toInt()
                view.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(width * 2, View.MeasureSpec.AT_MOST))
                view.layout(0, 0, view.measuredWidth, view.measuredHeight)
                val image = Bitmap.createBitmap(width, view.height, Bitmap.Config.ARGB_8888)
                view.draw(Canvas(image))
                File(dir, "$name.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
                return image
            }
            for (mode in listOf("light", "dark")) {
                dark.value = mode == "dark"
                expanded.value = false
                val before = capture("$mode-collapsed")
                expanded.value = true
                val after = capture("$mode-expanded")
                assertFalse("Expansion must change rendered pixels", before.sameAs(after))
            }
        } finally {
            controller.pause().stop().destroy()
        }
    }
}
