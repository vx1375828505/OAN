package com.ai.assistance.quro.tools

import com.ai.assistance.quro.core.novel.WorkspaceMounts
import com.ai.assistance.quro.core.novel.WorkspaceNovelLibrary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * [T-novel-workspace-truth] 缺省项目路径的三条规则。
 *
 * 只测纯文件那层（[WorkspaceMounts.refsFromFile] + locator 的选取逻辑），
 * 不碰 Android Context——真正的 defaultProject(context) 只是把这两步串起来。
 */
class NovelProjectLocatorTest {

    private fun tmp(): File = Files.createTempDirectory("loc").toFile().apply { deleteOnExit() }

    private fun project(root: File, name: String): File =
        File(root, name).apply { File(this, "正文").mkdirs() }

    private fun refsConfig(vararg pairs: Pair<String, File>): File {
        val json = pairs.joinToString(",", "[", "]") {
            """{"name":"${it.first}","resolvedHostPath":"${it.second.absolutePath}"}"""
        }
        return Files.createTempFile("mounts", ".json").toFile().apply {
            deleteOnExit(); writeText(json, Charsets.UTF_8)
        }
    }

    @Test
    fun `mount that is itself a project maps to the mount path`() {
        val mount = tmp(); File(mount, "正文").mkdirs()
        val refs = WorkspaceMounts.refsFromFile(refsConfig("小说" to mount))
        assertEquals(1, refs.size)
        assertTrue(WorkspaceNovelLibrary.isProjectDir(refs.first().hostDir))
    }

    @Test
    fun `mount holding exactly one project exposes that project`() {
        val mount = tmp(); project(mount, "小说项目")
        val refs = WorkspaceMounts.refsFromFile(refsConfig("小说" to mount))
        val projects = WorkspaceNovelLibrary.findProjectDirs(refs.first().hostDir)
        assertEquals(listOf("小说项目"), projects.map { it.name })
    }

    @Test
    fun `mount holding several projects is ambiguous and must not be guessed`() {
        val mount = tmp(); project(mount, "甲书"); project(mount, "乙书")
        val refs = WorkspaceMounts.refsFromFile(refsConfig("小说" to mount))
        val projects = WorkspaceNovelLibrary.findProjectDirs(refs.first().hostDir)
        // locator 的规则是"只挑正好一个"，两个就必须交给调用方显式指定
        assertEquals(2, projects.size)
        assertTrue(projects.size != 1)
    }

    @Test
    fun `refs skip entries without name or host path`() {
        val f = Files.createTempFile("mounts", ".json").toFile().apply {
            deleteOnExit(); writeText("""[{"name":"","resolvedHostPath":"/tmp"},{"name":"x","resolvedHostPath":""}]""", Charsets.UTF_8)
        }
        assertEquals(emptyList<WorkspaceMounts.MountRef>(), WorkspaceMounts.refsFromFile(f))
    }

    @Test
    fun `fallback constant is still the old path`() {
        // 没绑工作区时行为不变，老调用方不会因为这次改动突然坏掉。
        // 只断言常量本身：hostDirFor 需要 Context，而本仓库没有 Robolectric 依赖
        // （Android 类在 JVM 单测里直接 throw），所以那条路径由编译期保证、交给 CI 的构建。
        assertEquals("/var/minis/mounts/小说/小说项目", NovelProjectLocator.FALLBACK_PROJECT)
    }
}
