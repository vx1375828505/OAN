package com.ai.assistance.quro.data

import com.ai.assistance.quro.data.UpdatePolicy.Channel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [T-oan-self-update] OAN checks its own GitHub releases (vx1375828505/OAN),
 * reads `OAN-v<versionName>-build<versionCode>.apk`, never takes an APK from
 * anywhere else, never hands a differently signed package to the installer,
 * and prompts on launch at most once a day per build.
 */
class OanSelfUpdateTest {

    private val repo = "vx1375828505/OAN"
    private fun url(tag: String, name: String) = "https://github.com/$repo/releases/download/$tag/$name"
    private fun asset(tag: String, name: String, u: String = url(tag, name)) = UpdatePolicy.Asset(name, u, 10, null)
    private fun rel(tag: String, vararg assets: UpdatePolicy.Asset) =
        UpdatePolicy.Release(tag, "OAN $tag", prerelease = false, draft = false, body = "notes", assets = assets.toList(), htmlUrl = "https://github.com/$repo/releases/tag/$tag")

    // ── Versions ────────────────────────────────────────────────────────────

    @Test
    fun `version names compare numerically, with or without the v`() {
        val c = UpdatePolicy::compareVersionNames
        assertTrue(c("v1.19", "1.18") > 0)
        assertTrue(c("1.18", "v1.19") < 0)
        assertEquals(0, c("v1.18", "1.18"))
        assertEquals(0, c("1.18", "1.18.0"))
        assertTrue("1.10 is newer than 1.9", c("1.10", "1.9") > 0)
        assertTrue(c("2.0", "1.99") > 0)
        assertTrue(c("1.18.1", "1.18") > 0)
    }

    @Test
    fun `the OAN asset name gives version and build`() {
        val p = UpdatePolicy::parseApkName
        assertEquals(UpdatePolicy.ApkName("1.19", 41, null), p("OAN-v1.19-build41.apk"))
        assertEquals(UpdatePolicy.ApkName("1.19", 41, null), p("OAN-1.19-build41.apk"))
        assertEquals(UpdatePolicy.ApkName("1.20.1", 45, "arm64-v8a"), p("OAN-v1.20.1-build45-arm64-v8a.apk"))
        // The v1.17 / v1.18 names carry no build: outside the protocol.
        assertNull(p("OAN-v1.18.apk"))
        for (bad in listOf("OAN-v-build41.apk", "OAN-vX-build41.apk", "OAN-v1.19-buildX.apk", "OAN-v1.19-build41.zip", "oan.apk")) {
            assertNull(bad, p(bad))
        }
    }

    // ── Where the APK comes from ────────────────────────────────────────────

    @Test
    fun `only this repo's release downloads count`() {
        val f = UpdatePolicy::isReleaseAssetOf
        assertTrue(f(url("v1.19", "OAN-v1.19-build41.apk"), repo))
        assertTrue("GitHub may spell the owner differently", f("https://github.com/VX1375828505/oan/releases/download/v1.19/a.apk", repo))
        assertFalse(f("https://github.com/OpenMinis/OpenMinis/releases/download/1.19/MinisApp-1.19-build41-arm64-v8a.apk", repo))
        assertFalse(f("https://github.com/vx1375828505/OAN-fork/releases/download/v1.19/a.apk", repo))
        assertFalse(f("http://github.com/$repo/releases/download/v1.19/a.apk", repo))
        assertFalse(f("https://evil.example/$repo/releases/download/v1.19/a.apk", repo))
        assertFalse(f("https://github.com/$repo/releases/download/../../x/a.apk", repo))
        assertFalse(f("https://github.com/$repo/releases/download/", repo))
    }

    @Test
    fun `a newer OAN release is offered by build number`() {
        val abis = listOf("arm64-v8a")
        val c = UpdatePolicy.toCandidate(rel("v1.19", asset("v1.19", "OAN-v1.19-build41.apk")), abis, repo)!!
        assertEquals("1.19", c.versionName)
        assertEquals(41, c.versionCode)
        assertTrue(UpdatePolicy.isNewer(c, Channel.STABLE, "1.18", 40))
        assertFalse("same build", UpdatePolicy.isNewer(c, Channel.STABLE, "1.19", 41))
        assertFalse("older build", UpdatePolicy.isNewer(c, Channel.STABLE, "1.20", 42))
        // The installed 1.18 against its own old-name release: not an update.
        val old = UpdatePolicy.toCandidate(rel("v1.18", asset("v1.18", "OAN-v1.18.apk")), abis, repo)!!
        assertNull(old.versionCode)
        assertFalse(UpdatePolicy.isNewer(old, Channel.STABLE, "1.18", 40))
        assertEquals(c, UpdatePolicy.pickUpdate(listOf(old, c), Channel.STABLE, "1.18", 40))
    }

    @Test
    fun `an APK hosted outside the repo's releases is never a candidate`() {
        val foreign = asset("v1.19", "OAN-v1.19-build41.apk", "https://example.com/OAN-v1.19-build41.apk")
        assertNull(UpdatePolicy.toCandidate(rel("v1.19", foreign), listOf("arm64-v8a"), repo))
    }

    // ── Before the installer ────────────────────────────────────────────────

    @Test
    fun `a differently signed package never reaches the installer`() {
        val pkg = "com.ai.assistance.quro"
        assertEquals("signature", UpdatePolicy.archiveRefusal(pkg, 41L, pkg, 40L, sameSigner = false))
        assertNull(UpdatePolicy.archiveRefusal(pkg, 41L, pkg, 40L, sameSigner = true))
        assertNull("unreadable signers: the system installer decides", UpdatePolicy.archiveRefusal(pkg, 41L, pkg, 40L, sameSigner = null))
        assertEquals("package", UpdatePolicy.archiveRefusal("other.app", 41L, pkg, 40L, sameSigner = false))
        assertEquals("not-newer", UpdatePolicy.archiveRefusal(pkg, 40L, pkg, 40L, sameSigner = true))
    }

    // ── Launch prompt ───────────────────────────────────────────────────────

    private val day = UpdatePolicy.LAUNCH_PROMPT_INTERVAL_MS

    private fun prompt(
        badge: Boolean = true,
        release: Boolean = true,
        available: Int? = 41,
        promptedCode: Int? = null,
        promptedAt: Long? = null,
        now: Long = 10 * day,
    ) = UpdatePolicy.shouldPromptOnLaunch(badge, release, available, promptedCode, promptedAt, now)

    @Test
    fun `the launch prompt shows once a day per build, only with the badge on`() {
        assertTrue("first time", prompt())
        assertFalse("no badge (skipped, downloaded, auto off, up to date)", prompt(badge = false))
        assertFalse("debug build", prompt(release = false))
        assertFalse("nothing known", prompt(available = null))
        assertFalse("shown an hour ago", prompt(promptedCode = 41, promptedAt = 10 * day - 60 * 60 * 1000))
        assertTrue("a day later", prompt(promptedCode = 41, promptedAt = 9 * day))
        assertTrue("a newer build than the one shown", prompt(available = 42, promptedCode = 41, promptedAt = 10 * day))
        assertTrue("clock moved back", prompt(promptedCode = 41, promptedAt = 11 * day))
    }
}
