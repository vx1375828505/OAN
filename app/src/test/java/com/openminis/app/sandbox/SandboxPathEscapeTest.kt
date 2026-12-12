package com.ai.assistance.quro.sandbox

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

/**
 * [T-audit] 沙箱路径 → 宿主文件的映射要先按 Linux 语义归一化 `..`。
 * 以前 `/var/minis/mounts/书/../../../x` 会拼成 `File(挂载目录, "../../../x")`，
 * 在宿主上跳出挂载点，能读到应用私有目录。
 */
class SandboxPathEscapeTest {

    private val mount = "/var/minis/test-escape-probe"

    @get:Rule
    val tmp = TemporaryFolder()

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

    // [T-sandbox-symlink] 目录里的符号链接指到挂载点外面：宿主上按真实路径核，拒掉。

    @Test
    fun `symlink pointing outside the mount is refused`() {
        val host = tmp.newFolder("mount")
        val secret = tmp.newFolder("private")
        File(secret, "config.xml").writeText("key")
        Files.createSymbolicLink(File(host, "escape").toPath(), secret.toPath())
        PRootKernel.addBindMount(mount, host.path)
        assertNull(PRootKernel.resolveHostPath("$mount/escape/config.xml"))
        assertNull("还没建的文件也不能经链接写到外面", PRootKernel.resolveHostPath("$mount/escape/new.txt"))
    }

    @Test
    fun `symlink staying inside the mount still works`() {
        val host = tmp.newFolder("mount")
        val real = File(host, "正文").apply { mkdirs() }
        File(real, "第001章.txt").writeText("x")
        Files.createSymbolicLink(File(host, "快捷").toPath(), real.toPath())
        PRootKernel.addBindMount(mount, host.path)
        val f = PRootKernel.resolveHostPath("$mount/快捷/第001章.txt")
        assertNotNull(f)
        assertEquals("x", f!!.readText())
        // 普通文件、还没建的文件照常
        assertNotNull(PRootKernel.resolveHostPath("$mount/正文/第002章.txt"))
        assertEquals(host.path, PRootKernel.resolveHostPath(mount)?.path)
    }

    @Test
    fun `confineTo compares real paths`() {
        val base = tmp.newFolder("base")
        val outside = tmp.newFolder("outside")
        assertNotNull(PRootKernel.confineTo(base, File(base, "a/b.txt"), "/x"))
        assertNull(PRootKernel.confineTo(base, File(outside, "b.txt"), "/x"))
        // 前缀相同但不是子目录（base2 不在 base 里）
        val sibling = tmp.newFolder("base2")
        assertNull(PRootKernel.confineTo(base, File(sibling, "c.txt"), "/x"))
    }
}
