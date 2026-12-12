package com.ai.assistance.quro.core.novel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** [T-novel-font-verify] 下载的字体必须大小、指纹都和官方那份一致。 */
class NovelFontVerifyTest {

    private fun file(bytes: ByteArray): File =
        Files.createTempFile("font", ".ttf").toFile().apply {
            deleteOnExit()
            writeBytes(bytes)
        }

    @Test
    fun `sha256 matches a known value`() {
        // "abc" 的 SHA-256（FIPS 180-2 附录给的标准答案）
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            NovelFontStore.sha256Hex(file("abc".toByteArray())),
        )
    }

    @Test
    fun `a file with the expected size and hash passes`() {
        val f = file("abc".toByteArray())
        assertNull(
            NovelFontStore.verifyDownloaded(
                f,
                expectedBytes = 3,
                expectedSha256 = "BA7816BF8F01CFEA414140DE5DAE2223B00361A396177A9CB410FF61F20015AD",
            ),
        )
    }

    @Test
    fun `wrong size or wrong hash is refused`() {
        val f = file("abd".toByteArray())
        assertNotNull(NovelFontStore.verifyDownloaded(f, expectedBytes = 4, expectedSha256 = "x"))
        assertNotNull(
            NovelFontStore.verifyDownloaded(
                f,
                expectedBytes = 3,
                expectedSha256 = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            ),
        )
    }

    @Test
    fun `pinned values describe the v1_530 full font`() {
        assertEquals(25_928_940L, NovelFontStore.EXPECTED_BYTES)
        assertEquals(64, NovelFontStore.FONT_SHA256.length)
    }
}
