package com.ai.assistance.quro.ui.novel

import com.ai.assistance.quro.ProductionSources
import org.junit.Assert.assertTrue
import org.junit.Test

/** [T-novel-focus] 专注写作：一键收起所有栏，只剩正文；返回或「退出专注」恢复。 */
class NovelFocusModeTest {
    private val editor = ProductionSources.read("ui/novel/NovelChapterEditorScreen.kt")
    private val scaffold = ProductionSources.read("ui/settings/SettingsComponents.kt")

    @Test
    fun `focus hides the top bar, the status bar, chapter-end buttons and the progress line`() {
        assertTrue(editor.contains("topBarVisible = !focusMode,"))
        assertTrue(editor.contains("visible = current != null && !focusMode,"))
        assertTrue(Regex("""if \(!focusMode\) \{\s*ChapterEndNav\(""").containsMatchIn(editor))
        assertTrue(Regex("""if \(!focusMode\) \{\s*NovelScrollProgressLine\(""").containsMatchIn(editor))
        assertTrue(editor.contains("FocusSystemBars(hidden = focusMode)"))
    }

    @Test
    fun `back leaves focus before it leaves the editor`() {
        val leave = editor.indexOf("BackHandler(enabled = !isLoading && chapter != null) { saveAndBack() }")
        val exitFocus = editor.indexOf("BackHandler(enabled = focusMode) { focusMode = false }")
        assertTrue("both handlers exist", leave >= 0 && exitFocus >= 0)
        assertTrue("the later one wins, so focus is registered after", exitFocus > leave)
        assertTrue(editor.contains("FocusExitChip(onClick = { focusMode = false })"))
    }

    @Test
    fun `system bars always come back`() {
        val fn = editor.substringAfter("private fun FocusSystemBars(")
        assertTrue(fn.contains("onDispose {"))
        assertTrue(fn.contains("controller?.show(androidx.core.view.WindowInsetsCompat.Type.systemBars())"))
    }

    @Test
    fun `other screens keep their top bar`() {
        assertTrue(scaffold.contains("topBarVisible: Boolean = true,"))
        assertTrue(scaffold.contains("visible = topBarVisible,"))
    }
}
