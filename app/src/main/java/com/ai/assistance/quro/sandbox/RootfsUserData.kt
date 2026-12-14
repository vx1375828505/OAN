package com.ai.assistance.quro.sandbox

import java.io.File
import java.nio.file.Files

/**
 * [T-oan-rootfs-keep-user-files] Files that live under the rootfs but belong to
 * the user: home directories and hand-installed tools.
 *
 * The agent's file tools resolve `/root/…`, `/home/…` and `/opt/…` straight to
 * `filesDir/alpine-rootfs/…` whether or not the rootfs is installed yet. Before
 * the rootfs shipped in the APK (issue #34, up to v1.18), every launch tried to
 * install it, deleted the whole directory as a "partial install", then failed —
 * so a novel draft the AI saved to /root was wiped on the next launch, and the
 * first successful install after upgrading would wipe the last ones too.
 *
 * Now the install moves these directories aside before cleaning up and moves
 * them back after extraction, before the install is marked complete. The keep
 * directory survives a failed or interrupted install and is merged again on the
 * next try, so nothing is lost in between.
 */
internal object RootfsUserData {
    /** Top-level rootfs directories whose contents are the user's, not Alpine's. */
    val KEEP_DIRS = listOf("root", "home", "opt")

    /** Move [KEEP_DIRS] from [rootfsDir] into [keepDir]; files already in [rootfsDir] are newer and win. */
    fun stash(rootfsDir: File, keepDir: File) {
        for (name in KEEP_DIRS) {
            val src = File(rootfsDir, name)
            if (exists(src)) mergeMove(src, File(keepDir, name))
        }
    }

    /** Move everything from [keepDir] back into [rootfsDir]; the user's files win over freshly extracted ones. Deletes [keepDir]. */
    fun restore(keepDir: File, rootfsDir: File) {
        if (!keepDir.exists()) return
        for (name in KEEP_DIRS) {
            val src = File(keepDir, name)
            if (exists(src)) mergeMove(src, File(rootfsDir, name))
        }
        keepDir.deleteRecursively()
    }

    /**
     * Move [src] to [dst]. Directories are merged entry by entry; for anything
     * else (a file, or a symlink, which is moved as a link and never followed)
     * [src] replaces [dst].
     */
    fun mergeMove(src: File, dst: File) {
        if (isRealDir(src) && isRealDir(dst)) {
            src.listFiles()?.forEach { mergeMove(it, File(dst, it.name)) }
            src.delete()
            return
        }
        if (exists(dst)) {
            if (isRealDir(dst)) dst.deleteRecursively() else dst.delete()
        }
        dst.parentFile?.mkdirs()
        if (!src.renameTo(dst)) {
            if (Files.isSymbolicLink(src.toPath())) {
                Files.copy(src.toPath(), dst.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS)
                src.delete()
            } else {
                src.copyRecursively(dst, overwrite = true)
                src.deleteRecursively()
            }
        }
    }

    private fun isRealDir(f: File) = f.isDirectory && !Files.isSymbolicLink(f.toPath())
    private fun exists(f: File) = f.exists() || Files.isSymbolicLink(f.toPath())
}
