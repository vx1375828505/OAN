package com.openminis.app.core.novel

import com.ai.assistance.quro.core.novel.WorkspaceNovelLibrary
import com.ai.assistance.quro.core.novel.WorkspaceMounts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * [T-novel-workspace-truth] 建书目标选择里**不依赖 Context** 的那部分规则。
 *
 * 选目标的三条规则（挂载点自己不是项目、优先已放书的那个、没有候选就返回 null）
 * 都建立在 refs + findProjectDirs 上，所以这里按同样的组合验一遍。
 * 真正 createWorkspaceWork 会铺骨架、要 Context，交给 CI 的构建与界面手测。
 */
class WorkspaceCreateTargetTest {

    private fun tmp(): File = Files.createTempDirectory("create").toFile().apply { deleteOnExit() }

    private fun project(root: File, name: String): File =
        File(root, name).apply { File(this, "正文").mkdirs() }

    private fun config(vararg pairs: Pair<String, File>): File {
        val json = pairs.joinToString(",", "[", "]") {
            """{"name":"${it.first}","resolvedHostPath":"${it.second.absolutePath}"}"""
        }
        return Files.createTempFile("m", ".json").toFile().apply {
            deleteOnExit(); writeText(json, Charsets.UTF_8)
        }
    }

    @Test
    fun `a mount that is already a project is not a create target`() {
        val mount = tmp(); File(mount, "正文").mkdirs()
        val refs = WorkspaceMounts.refsFromFile(config("单本" to mount))
        val candidates = refs.filterNot { WorkspaceNovelLibrary.isProjectDir(it.hostDir) }
        assertTrue("挂载点本身就是一本书时，不该再往里套一层新书", candidates.isEmpty())
    }

    @Test
    fun `mounts holding more books win as the target`() {
        val empty = tmp()
        val busy = tmp(); project(busy, "甲书"); project(busy, "乙书")
        val refs = WorkspaceMounts.refsFromFile(config("空" to empty, "常用" to busy))
            .filterNot { WorkspaceNovelLibrary.isProjectDir(it.hostDir) }
        val best = refs.map { it to WorkspaceNovelLibrary.findProjectDirs(it.hostDir).size }
            .sortedByDescending { it.second }.first()
        assertEquals("常用", best.first.name)
        assertEquals(2, best.second)
    }

    @Test
    fun `no mounts means no workspace target`() {
        val refs = WorkspaceMounts.refsFromFile(File("/nope/missing.json"))
        assertTrue(refs.isEmpty())
    }

    @Test
    fun `new book becomes a workspace work once the folder has a text dir`() {
        val mount = tmp()
        val dir = project(mount, "新书")
        val works = WorkspaceNovelLibrary.worksIn(listOf(mount))
        assertEquals(1, works.size)
        assertEquals("新书", works.first().title)
        assertTrue(WorkspaceNovelLibrary.isProjectDir(dir))
        assertNotNull(WorkspaceNovelLibrary.workIdFor(dir, mount))
    }
}
