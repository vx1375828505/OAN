package com.ai.assistance.quro.sandbox

import com.ai.assistance.quro.ProductionSources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * [T-rootfs-assets] Issue #34 ("rootfs用不了"): the APK never shipped the
 * Alpine rootfs (assets/alpine-minirootfs.tar.gz) nor the proot binary
 * (jniLibs/arm64-v8a/libproot.so) — the base's build steps were not ported.
 * Both are build artifacts produced in CI, so these guards pin the CI wiring
 * and the names the runtime looks up. The on-APK check itself runs in the
 * workflow ("核对 APK 里的沙箱件").
 */
class SandboxAssetsBuildGuardTest {

    private val repoRoot: File get() = ProductionSources.moduleDir.parentFile

    private fun repoFile(rel: String): File = File(repoRoot, rel).also {
        assertTrue("missing ${it.absolutePath}", it.isFile)
    }

    @Test
    fun `both workflows build proot and fetch the rootfs before assembling`() {
        for (wf in listOf(".github/workflows/build.yml", ".github/workflows/release.yml")) {
            val y = repoFile(wf).readText()
            val prep = y.indexOf("deps/build_proot.sh\n")
            val rootfs = y.indexOf("scripts/prepare_android_sandbox.sh\n")
            val assemble = y.indexOf("./gradlew :app:assemble")
            assertTrue("$wf builds libproot.so", prep > 0)
            assertTrue("$wf fetches the rootfs", rootfs > 0)
            assertTrue("$wf prepares the sandbox before assembling", assemble > prep && assemble > rootfs)
            assertTrue("$wf checks out the pinned proot fork", y.contains("repository: OpenMinis/proot"))
            for (entry in listOf(
                "lib/arm64-v8a/libproot.so",
                "lib/arm64-v8a/libproot-loader.so",
                "assets/alpine-minirootfs.tar.gz",
            )) {
                assertTrue("$wf verifies $entry is in the APK", y.contains(entry))
            }
        }
    }

    @Test
    fun `scripts write exactly the files the runtime opens`() {
        val proot = repoFile("deps/build_proot.sh").readText()
        assertTrue(proot.contains("JNILIBS_DIR=\"\$PROJECT_ROOT/app/src/main/jniLibs/arm64-v8a\""))
        assertTrue(proot.contains("JNILIBS_BIN=\"\$JNILIBS_DIR/libproot.so\""))
        val rootfs = repoFile("scripts/prepare_android_sandbox.sh").readText()
        assertTrue(rootfs.contains("ASSETS_DIR=\"\$PROJECT_ROOT/app/src/main/assets\""))
        assertTrue(rootfs.contains("ROOTFS_FILE=\"\$ASSETS_DIR/alpine-minirootfs.tar.gz\""))
        assertTrue("rootfs download is checksum-verified", rootfs.contains("\$ALPINE_URL.sha256"))

        val mgr = ProductionSources.read("sandbox/RootfsManager.kt")
        assertTrue(mgr.contains("private const val ROOTFS_ASSET = \"alpine-minirootfs.tar.gz\""))
        assertTrue(mgr.contains("File(context.applicationInfo.nativeLibraryDir, \"libproot.so\")"))
    }

    @Test
    fun `vendored loaders are still the pinned Termux builds`() {
        val proot = repoFile("deps/build_proot.sh").readText()
        val jni = File(ProductionSources.moduleDir, "src/main/jniLibs/arm64-v8a")
        for ((name, key) in listOf("libproot-loader.so" to "WANT_LOADER64", "libproot-loader32.so" to "WANT_LOADER32")) {
            val want = Regex("$key=\"([0-9a-f]{64})\"").find(proot)?.groupValues?.get(1)
            val have = java.security.MessageDigest.getInstance("SHA-256")
                .digest(File(jni, name).readBytes()).joinToString("") { "%02x".format(it) }
            assertEquals(name, want, have)
        }
    }

    @Test
    fun `missing rootfs asset gives a readable error`() {
        val mgr = ProductionSources.read("sandbox/RootfsManager.kt")
        assertTrue(mgr.contains("This APK does not contain the Linux rootfs"))
    }
}
