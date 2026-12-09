package com.ai.assistance.quro.deeplink

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/** [T-audit] 外部链接里的终端命令只能预填，不能带回车直接执行。 */
class DeepLinkInitCommandTest {

    @Test
    fun `newlines and control characters are replaced`() {
        val out = DeepLinkHandler.sanitizeInitCommand("rm -rf /x\nreboot\r\u001B[2J")
        assertFalse(out.contains('\n'))
        assertFalse(out.contains('\r'))
        assertFalse(out.contains('\u001B'))
    }

    @Test
    fun `plain commands are untouched`() {
        assertEquals("ls -la /var/minis", DeepLinkHandler.sanitizeInitCommand("ls -la /var/minis"))
    }
}
