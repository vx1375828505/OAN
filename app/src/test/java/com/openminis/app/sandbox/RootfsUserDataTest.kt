package com.ai.assistance.quro.sandbox

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

/** [T-oan-rootfs-keep-user-files] A (re)install of the rootfs must not eat the user's files. */
class RootfsUserDataTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun write(f: File, text: String) { f.parentFile!!.mkdirs(); f.writeText(text) }

    @Test
    fun filesSurviveStashWipeExtractRestore() {
        val rootfs = tmp.newFolder("alpine-rootfs")
        val keep = File(tmp.root, "keep")
        write(File(rootfs, "root/小说/第一章.md"), "draft")
        write(File(rootfs, "home/a/notes.txt"), "n")
        write(File(rootfs, "opt/bin/tool"), "t")
        write(File(rootfs, "etc/junk"), "partial")

        RootfsUserData.stash(rootfs, keep)
        rootfs.deleteRecursively()
        // fresh extraction ships its own /root file
        write(File(rootfs, "root/.profile"), "alpine")
        write(File(rootfs, "etc/os-release"), "alpine")
        RootfsUserData.restore(keep, rootfs)

        assertEquals("draft", File(rootfs, "root/小说/第一章.md").readText())
        assertEquals("n", File(rootfs, "home/a/notes.txt").readText())
        assertEquals("t", File(rootfs, "opt/bin/tool").readText())
        assertEquals("alpine", File(rootfs, "root/.profile").readText())
        assertFalse(File(rootfs, "etc/junk").exists())
        assertFalse(keep.exists())
    }

    @Test
    fun keptFilesSurviveAFailedInstallAndNewerOnesWin() {
        val rootfs = tmp.newFolder("alpine-rootfs")
        val keep = File(tmp.root, "keep")
        write(File(rootfs, "root/a.txt"), "v1")
        write(File(rootfs, "root/b.txt"), "only-old")
        RootfsUserData.stash(rootfs, keep)
        rootfs.deleteRecursively()
        // install failed; the AI writes again before the next attempt
        write(File(rootfs, "root/a.txt"), "v2")
        RootfsUserData.stash(rootfs, keep)
        rootfs.deleteRecursively()
        rootfs.mkdirs()
        RootfsUserData.restore(keep, rootfs)

        assertEquals("v2", File(rootfs, "root/a.txt").readText())
        assertEquals("only-old", File(rootfs, "root/b.txt").readText())
    }

    @Test
    fun symlinksAreMovedNotFollowed() {
        val rootfs = tmp.newFolder("alpine-rootfs")
        val keep = File(tmp.root, "keep")
        val outside = tmp.newFolder("outside")
        write(File(outside, "secret"), "s")
        File(rootfs, "root").mkdirs()
        Files.createSymbolicLink(File(rootfs, "root/link").toPath(), outside.toPath())

        RootfsUserData.stash(rootfs, keep)
        rootfs.deleteRecursively()
        rootfs.mkdirs()
        RootfsUserData.restore(keep, rootfs)

        assertTrue(Files.isSymbolicLink(File(rootfs, "root/link").toPath()))
        assertEquals("s", File(outside, "secret").readText())
        assertEquals(listOf("secret"), outside.list()!!.toList())
    }
}
