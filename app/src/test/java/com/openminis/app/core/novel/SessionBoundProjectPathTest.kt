package com.openminis.app.core.novel

import com.ai.assistance.quro.core.novel.WorkspaceMounts
import com.ai.assistance.quro.tools.NovelProjectLocator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * [T-novel-work-inherit] 会话绑定的书 → 工具用的沙箱路径。
 * 绑定本身存在 SharedPreferences 里要 Context，这里只钉"宿主目录怎么换成沙箱路径"。
 */
class SessionBoundProjectPathTest {

    private fun tmp(): File = Files.createTempDirectory("bind").toFile().apply { deleteOnExit() }

    @Test
    fun `book under a mount maps to mounts name plus relative path`() {
        val mount = tmp()
        val book = File(mount, "我的书").apply { File(this, "正文").mkdirs() }
        val refs = listOf(WorkspaceMounts.MountRef("小说", mount))
        assertEquals("/var/minis/mounts/小说/我的书", NovelProjectLocator.sandboxPathFor(book, refs))
    }

    @Test
    fun `mount that is itself the book maps to the mount root`() {
        val mount = tmp().apply { File(this, "正文").mkdirs() }
        val refs = listOf(WorkspaceMounts.MountRef("单本", mount))
        assertEquals("/var/minis/mounts/单本", NovelProjectLocator.sandboxPathFor(mount, refs))
    }

    @Test
    fun `book outside every mount gives null`() {
        val refs = listOf(WorkspaceMounts.MountRef("小说", tmp()))
        assertNull(NovelProjectLocator.sandboxPathFor(tmp(), refs))
    }

    @Test
    fun `a sibling folder with the mount name as prefix is not inside it`() {
        val parent = tmp()
        val mount = File(parent, "小说").apply { mkdirs() }
        val sibling = File(parent, "小说备份/书").apply { mkdirs() }
        val refs = listOf(WorkspaceMounts.MountRef("小说", mount))
        assertNull(NovelProjectLocator.sandboxPathFor(sibling, refs))
    }
}
