package com.ai.assistance.quro.core.novel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * [T-novel-workspace-truth] 读挂载配置这一小段。
 *
 * 重点守一件事：**格式对不上时必须静默返回空，而不是抛异常**——
 * 这个函数被作品列表调用，抛出去就是界面打不开。
 */
class WorkspaceMountsTest {

    private fun file(content: String): File =
        Files.createTempFile("mounts", ".json").toFile().apply {
            deleteOnExit()
            writeText(content, Charsets.UTF_8)
        }

    @Test
    fun `top-level array is the real on-disk shape`() {
        // MountedFoldersStore 落盘的是 List<Entry> 直接序列化，顶层是数组。
        // 这条断言就是当初那个"按对象取 entries 会永远返回空"的坑的回归测试。
        val live = tmpDirWithContent()
        val f = file("""[{"name":"小说","resolvedHostPath":"${live.absolutePath}"},{"name":"Ai","resolvedHostPath":""}]""")
        val roots = WorkspaceMounts.rootsFromFile(f)
        assertEquals(listOf(live.absolutePath), roots.map { it.absolutePath })
    }

    @Test
    fun `object wrapper with entries still parses`() {
        val live = tmpDirWithContent()
        val f = file("""{"version":1,"entries":[{"resolvedHostPath":"${live.absolutePath}"}]}""")
        assertEquals(1, WorkspaceMounts.rootsFromFile(f).size)
    }

    @Test
    fun `blank missing and non-directory paths are dropped`() {
        val f = file("""[{"resolvedHostPath":""},{"resolvedHostPath":"/definitely/not/here/1234"},{"resolvedHostPath":"/tmp"}]""")
        val roots = WorkspaceMounts.rootsFromFile(f)
        assertTrue("只剩真存在的目录", roots.size <= 1)
        roots.forEach { assertTrue(it.isDirectory) }
    }

    @Test
    fun `corrupt or missing config yields empty list, never throws`() {
        assertEquals(emptyList<File>(), WorkspaceMounts.rootsFromFile(File("/nope/nope.json")))
        assertEquals(emptyList<File>(), WorkspaceMounts.rootsFromFile(file("{{{不是json")))
        assertEquals(emptyList<File>(), WorkspaceMounts.rootsFromFile(file("")))
    }

    private fun tmpDirWithContent(): File =
        Files.createTempDirectory("mountroot").toFile().apply { deleteOnExit() }
}
