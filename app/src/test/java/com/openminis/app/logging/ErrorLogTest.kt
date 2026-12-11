package com.ai.assistance.quro.logging

import java.io.File
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * [T-error-log] The always-on error log: what goes in, what is masked, and
 * that it stays bounded. Plain JVM, temp directory.
 */
class ErrorLogTest {

    private lateinit var dir: File
    private var savedMax = 0L

    @Before
    fun setUp() {
        dir = Files.createTempDirectory("errorlog").toFile()
        savedMax = ErrorLog.MAX_FILE_BYTES
        ErrorLog.setDirForTest(dir)
    }

    @After
    fun tearDown() {
        ErrorLog.flush()
        ErrorLog.MAX_FILE_BYTES = savedMax
        ErrorLog.setDirForTest(null)
        dir.deleteRecursively()
    }

    private fun logText(): String {
        ErrorLog.flush()
        return ErrorLog.files().joinToString("") { it.readText() }
    }

    @Test fun recordWritesTimeCategoryVersionAndMessage() {
        ErrorLog.record("Chat reply", "Provider error: [500] upstream failed")
        val text = logText()
        assertTrue(text, text.startsWith(ErrorLog.ENTRY_MARK))
        assertTrue(text, text.contains("ERROR · Chat reply · v"))
        assertTrue(text, text.contains("Android "))
        assertTrue(text, text.contains("Provider error: [500] upstream failed"))
        assertEquals(1, ErrorLog.entryCount())
    }

    @Test fun throwableStackTraceIsWritten() {
        ErrorLog.record("Tool", "boom", IllegalStateException("bad state"))
        val text = logText()
        assertTrue(text, text.contains("java.lang.IllegalStateException: bad state"))
        assertTrue(text, text.contains("at com.ai.assistance.quro.logging.ErrorLogTest"))
    }

    @Test fun crashIsWrittenSynchronously() {
        ErrorLog.recordCrash(Thread.currentThread(), RuntimeException("crash here"))
        // No flush: a crash entry must already be on disk.
        val text = ErrorLog.files().joinToString("") { it.readText() }
        assertTrue(text, text.contains("CRASH · Crash"))
        assertTrue(text, text.contains("java.lang.RuntimeException: crash here"))
    }

    @Test fun secretsInMessagesAreMasked() {
        ErrorLog.record(
            "Chat reply",
            "Authorization: Bearer sk-abcdefghijklmnopqrstuvwxyz012345 x-api-key: abcdef123456789 " +
                "https://host/v1?key=AIzaSyA1234567890abcdefghijklmnopqrstu " +
                "{\"api_key\":\"secret-value-123\"}",
        )
        val text = logText()
        assertFalse(text, text.contains("sk-abcdefghijklmnopqrstuvwxyz012345"))
        assertFalse(text, text.contains("abcdef123456789"))
        assertFalse(text, text.contains("AIzaSyA1234567890abcdefghijklmnopqrstu"))
        assertFalse(text, text.contains("secret-value-123"))
        assertTrue(text, text.contains("Bearer ***"))
    }

    @Test fun redactCoversCommonKeyShapes() {
        val r = ErrorLog.redact(
            "a sk-ant-api03-ABCDEFGHIJKLMNOPQRST b ghp_ABCDEFGHIJKLMNOPQRSTUVWX12 " +
                "c github_pat_ABCDEFGHIJKLMNOPQRSTUV_xyz d eyJhbGciOiJIUzI1.eyJzdWIiOiIxMjM0.SflKxwRJSMeKKF2QT4f",
        )
        assertFalse(r, r.contains("ABCDEFGHIJKLMNOPQRST"))
        assertFalse(r, r.contains("eyJhbGciOiJIUzI1"))
        assertTrue(r, r.startsWith("a *** b *** c *** d ***"))
    }

    @Test fun ordinaryTextIsUntouched() {
        val s = "novel_write failed: 03_正文/第3章.md not found (max_tokens=4096, token count 1200)"
        assertEquals(s, ErrorLog.redact(s))
    }

    @Test fun longMessageIsCut() {
        ErrorLog.record("Chat reply", "x".repeat(ErrorLog.MAX_MESSAGE_CHARS + 500))
        val text = logText()
        assertTrue(text.contains("…[cut]"))
        assertFalse(text.contains("x".repeat(ErrorLog.MAX_MESSAGE_CHARS + 1)))
    }

    @Test fun sameErrorTwiceInARowIsKeptOnce() {
        ErrorLog.record("Tool", "same")
        ErrorLog.record("Tool", "same")
        ErrorLog.record("Tool", "other")
        ErrorLog.flush()
        assertEquals(2, ErrorLog.entryCount())
    }

    @Test fun fileRotatesAndStaysBounded() {
        ErrorLog.MAX_FILE_BYTES = 2_000
        repeat(60) { i -> ErrorLog.record("Tool", "error number $i " + "y".repeat(100)) }
        ErrorLog.flush()
        assertTrue(File(dir, ErrorLog.OLD_FILE_NAME).isFile)
        assertTrue(File(dir, ErrorLog.FILE_NAME).isFile)
        // Two files, each at most one entry past the cap.
        assertTrue("size=${ErrorLog.totalSize()}", ErrorLog.totalSize() < 2 * (2_000 + 1_000))
        assertTrue(logText().contains("error number 59"))
    }

    @Test fun clearDeletesBothFiles() {
        ErrorLog.MAX_FILE_BYTES = 500
        repeat(20) { i -> ErrorLog.record("Tool", "e$i " + "z".repeat(100)) }
        ErrorLog.clear()
        assertTrue(ErrorLog.files().isEmpty())
        assertEquals(0, ErrorLog.entryCount())
    }

    @Test fun exportHasHeaderAndEntries() {
        ErrorLog.record("SubAgent", "child=abcd1234 ended: model_error")
        val out = ErrorLog.exportText()
        assertTrue(out, out.startsWith("OAN error log"))
        assertTrue(out, out.contains("ended: model_error"))
    }

    @Test fun nothingIsWrittenBeforePrime() {
        ErrorLog.setDirForTest(null)
        ErrorLog.record("Tool", "lost")
        ErrorLog.flush()
        assertTrue(ErrorLog.files().isEmpty())
        assertEquals(0, dir.listFiles()?.size ?: 0)
    }
}
