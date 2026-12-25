package com.ai.assistance.quro.sandbox

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * [T-audit-formal-guard] 执行层正式稿隔离的回归测试。
 *
 * 威胁模型：WriteConfirmationGate 只能看见命令文本里字面出现的路径。
 * `python3 -c` 把正式稿路径拼出来、文本里只留一个已批准的可见路径，
 * 就能过文本门——guest 与 app 同 UID、PRoot bind 无只读，执行层若不设防，
 * 有限批准等于整个挂载的写权限。这里用临时目录模拟挂载树，验证
 * FormalMountGuard 的快照/回滚真的把批准外变更退回去。
 */
class FormalMountGuardTest {

    private class Fixture {
        val root: File = Files.createTempDirectory("formal-guard-test").toFile()
        val mountHost = File(root, "mount").apply { mkdirs() }
        val backupParent = File(root, "backups")
        val book = File(mountHost, "我的书").apply { mkdirs() }
        val formal = File(book, "正文/第1章.txt").apply {
            parentFile.mkdirs()
            writeText("正式稿原文", Charsets.UTF_8)
        }
        val draft = File(book, "草稿分支区/第1章.txt").apply {
            parentFile.mkdirs()
            writeText("旧草稿", Charsets.UTF_8)
        }
        val mounts = listOf(FormalMountGuard.MountRoot("/var/minis/mounts/小说", mountHost))

        fun capture(approved: Set<String>) =
            FormalMountGuard.capture(backupParent, mounts, approved)
    }

    @Test(timeout = 60_000)
    fun `approved visible path write is kept`() {
        val f = Fixture()
        val snapshot = f.capture(setOf("/var/minis/mounts/小说/我的书/草稿分支区"))
        // 命令只写批准目录内的草稿。
        f.draft.writeText("新草稿", Charsets.UTF_8)
        File(f.book, "草稿分支区/第2章.txt").writeText("新增草稿", Charsets.UTF_8)

        val report = snapshot.restoreUnauthorized()
        snapshot.discard(report)

        assertTrue("批准内写入不应被回滚：${report.changedGuestPaths}", report.changedGuestPaths.isEmpty())
        assertTrue(report.failures.isEmpty())
        assertEquals("新草稿", f.draft.readText(Charsets.UTF_8))
        assertEquals("正式稿原文", f.formal.readText(Charsets.UTF_8))
        assertFalse("干净回滚后备份应被删掉", snapshot.backupDir.exists())
    }

    @Test(timeout = 60_000)
    fun `unknown command writing formal path outside approval is rolled back`() {
        val f = Fixture()
        // 只批准了草稿目录；命令文本里也只出现这个可见路径，
        // 正式稿路径是运行时拼出来的（文本门看不见）。
        val snapshot = f.capture(setOf("/var/minis/mounts/小说/我的书/草稿分支区"))
        f.draft.writeText("新草稿", Charsets.UTF_8)
        // 越权：改正式稿、新建正式文件、删正式文件。
        f.formal.writeText("被偷改的正式稿", Charsets.UTF_8)
        val created = File(f.book, "正文/第99章.txt").apply { writeText("私加章节", Charsets.UTF_8) }

        val report = snapshot.restoreUnauthorized()
        snapshot.discard(report)

        assertEquals("正式稿必须恢复原文", "正式稿原文", f.formal.readText(Charsets.UTF_8))
        assertFalse("批准外新建文件必须被删", created.exists())
        assertEquals("批准内草稿写入保留", "新草稿", f.draft.readText(Charsets.UTF_8))
        assertTrue(
            "回滚清单应点名正式稿：${report.changedGuestPaths}",
            "/var/minis/mounts/小说/我的书/正文/第1章.txt" in report.changedGuestPaths,
        )
        assertTrue(
            "/var/minis/mounts/小说/我的书/正文/第99章.txt" in report.changedGuestPaths,
        )
        assertTrue(report.failures.isEmpty())
    }

    @Test(timeout = 60_000)
    fun `deleted formal file and directory are restored`() {
        val f = Fixture()
        val second = File(f.book, "正文/第2章.txt").apply { writeText("第二章原文", Charsets.UTF_8) }
        val snapshot = f.capture(setOf("/var/minis/mounts/小说/我的书/草稿分支区"))
        // 越权删除整个正文目录。
        File(f.book, "正文").deleteRecursively()

        val report = snapshot.restoreUnauthorized()
        snapshot.discard(report)

        assertEquals("正式稿原文", f.formal.readText(Charsets.UTF_8))
        assertEquals("第二章原文", second.readText(Charsets.UTF_8))
        assertTrue(report.failures.isEmpty())
    }

    @Test(timeout = 60_000)
    fun `approval for whole book covers formal writes inside it`() {
        val f = Fixture()
        // 用户明确批准整本书时，书内正式稿写入是批准内行为，不回滚——
        // 保护的是「有限批准不放大」，不是禁止用户授权。
        val snapshot = f.capture(setOf("/var/minis/mounts/小说/我的书"))
        f.formal.writeText("批准后改的正式稿", Charsets.UTF_8)

        val report = snapshot.restoreUnauthorized()
        snapshot.discard(report)

        assertTrue(report.changedGuestPaths.isEmpty())
        assertEquals("批准后改的正式稿", f.formal.readText(Charsets.UTF_8))
    }

    @Test(timeout = 60_000)
    fun `sibling book is not covered by approval for one book`() {
        val f = Fixture()
        val otherBookFormal = File(f.mountHost, "另一本书/正文/第1章.txt").apply {
            parentFile.mkdirs()
            writeText("另一本原文", Charsets.UTF_8)
        }
        val snapshot = f.capture(setOf("/var/minis/mounts/小说/我的书"))
        otherBookFormal.writeText("越权改另一本", Charsets.UTF_8)

        val report = snapshot.restoreUnauthorized()
        snapshot.discard(report)

        assertEquals("另一本原文", otherBookFormal.readText(Charsets.UTF_8))
        assertTrue(report.changedGuestPaths.isNotEmpty())
    }

    @Test(timeout = 60_000)
    fun `read only commands do not require guard and unknown commands do`() {
        assertFalse(FormalMountGuard.requiresGuard("ls /var/minis/mounts/小说"))
        assertFalse(FormalMountGuard.requiresGuard("cat /var/minis/mounts/小说/我的书/正文/第1章.txt"))
        assertFalse(FormalMountGuard.requiresGuard("grep -r 关键词 /var/minis/mounts/小说 | head"))
        // 未知 / 解释器命令一律要保护，哪怕文本里只有已批准路径。
        assertTrue(
            FormalMountGuard.requiresGuard(
                "python3 -c \"open('/var/minis/mounts/小说/我的书/草稿分支区/x.txt','w')\"",
            ),
        )
        assertTrue(FormalMountGuard.requiresGuard("echo x > /var/minis/workspace/out.txt"))
        assertTrue(FormalMountGuard.requiresGuard("some-unknown-tool /var/minis/workspace"))
    }

    @Test(timeout = 60_000)
    fun `snapshot over size cap fails closed`() {
        val f = Fixture()
        try {
            FormalMountGuard.capture(
                f.backupParent, f.mounts,
                setOf("/var/minis/mounts/小说/我的书/草稿分支区"),
                maxBytes = 1,
            )
            fail("超限快照必须抛 GuardException，调用方据此不执行命令")
        } catch (e: FormalMountGuard.GuardException) {
            assertTrue(e.message!!.contains("命令未执行"))
        }
        // 半成品备份被清掉，不留垃圾。
        assertTrue(FormalMountGuard.staleBackups(f.backupParent).isEmpty())
    }

    @Test(timeout = 60_000)
    fun `stale backup from killed process is reported not auto restored`() {
        val f = Fixture()
        val snapshot = f.capture(setOf("/var/minis/mounts/小说/我的书/草稿分支区"))
        // 模拟进程中途被杀：不 restore、不 discard，备份留在原地。
        val stale = FormalMountGuard.staleBackups(f.backupParent)
        assertEquals(listOf(snapshot.backupDir), stale)
    }
}
