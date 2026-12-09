package com.ai.assistance.quro.sandbox

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File

/**
 * [T-audit] 沙箱路径 → 宿主文件的映射要先按 Linux 语义归一化 `..`。
 * 以前 `/var/minis/mounts/书/../../../x` 会拼成 `File(挂载目录, "../../../x")`，
 * 在宿主上跳出挂载点，能读到应用私有目录。
 */
class SandboxPathEscapeTest {

    private val mount = "/var/minis/test-escape-probe"

    @After
    fun cleanUp() {
        PRootKernel.bindMounts.remove(mount)
    }

    @Test
    fun `normalize follows linux semantics`() {
        assertEquals("/a/c", PRootKernel.normalizeLinuxPath("/a/b/../c"))
        assertEquals("/a/b", PRootKernel.normalizeLinuxPath("/a//./b/"))
        assertEquals("/x", PRootKernel.normalizeLinuxPath("/../../x"))
        assertEquals("/", PRootKernel.normalizeLinuxPath("/a/.."))
        assertEquals("a/b", PRootKernel.normalizeLinuxPath("a/./b"))
        assertNull("相对路径带 .. 没有确定含义", PRootKernel.normalizeLinuxPath("a/../../b"))
    }

    @Test
    fun `dot-dot inside a mount stays inside the mount`() {
        PRootKernel.addBindMount(mount, "/h/mount")
        val f = PRootKernel.resolveHostPath("$mount/章节/../规则.md")
        assertEquals(File("/h/mount", "规则.md").path, f?.path)
    }

    @Test
    fun `dot-dot cannot climb out of a mount on the host`() {
        PRootKernel.addBindMount(mount, "/h/mount")
        val f = PRootKernel.resolveHostPath("$mount/../../../data/secret.xml")
        // 归一化后是 /data/secret.xml：不再匹配这个挂载，绝不能落到 /h/mount/../.. 之类的宿主路径。
        val p = f?.path.orEmpty()
        assertFalse(p, p.contains(".."))
        assertFalse(p, p.startsWith("/h/"))
    }

    @Test
    fun `relative paths with dot-dot are refused`() {
        assertNull(PRootKernel.resolveHostPath("../etc/passwd"))
    }
}
