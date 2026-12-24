package com.ai.assistance.quro.logging

import android.content.Context
import android.os.Build
import android.util.Log
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * [T-error-log] Always-on error log ("报错日志").
 *
 * The base's [AppLogger] file log is off by default, so on a normal install a
 * failed model call, a failed tool or a sub-agent that died left nothing on
 * disk; only hard crashes reached `crash-*.log` (ACRA). This log is always on
 * and only takes errors, so it stays small enough to keep running:
 *
 *  - uncaught exceptions (crash) — from MinisApp's default handler chain
 *  - every [AppLogger.error] call
 *  - the error shown on a chat / sub-agent reply (model call failed, …)
 *  - a failed tool call (tool name + first line of its error)
 *  - a sub-agent run that ended without an answer (timeout / tool / model error)
 *
 * Each entry carries time, app version, Android version and device, and the
 * stack trace when there is one. Two files in `filesDir/logs`:
 * [FILE_NAME] and, once that passes [MAX_FILE_BYTES], [OLD_FILE_NAME] — so the
 * log never holds more than about twice the cap.
 *
 * Privacy: every entry goes through [redact] (API keys, bearer tokens, auth
 * headers, key-carrying URL params and JSON fields), messages are capped at
 * [MAX_MESSAGE_CHARS], and callers pass error text only — never chat or
 * chapter content.
 */
object ErrorLog {

    private const val TAG = "ErrorLog"
    const val FILE_NAME = "errors.log"
    const val OLD_FILE_NAME = "errors.1.log"

    // `var` only so tests can shrink it.
    @androidx.annotation.VisibleForTesting
    internal var MAX_FILE_BYTES = 512L * 1024
    internal const val MAX_MESSAGE_CHARS = 2000
    internal const val MAX_STACK_CHARS = 8000

    /** Same category + message again within this window is skipped (error loops). */
    private const val DEDUPE_WINDOW_MS = 3000L

    @Volatile
    private var dir: File? = null

    private val io = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
        Thread(r, "error-log").apply { isDaemon = true }
    }

    /** Waits until every queued [record] is on disk (tests, export). */
    fun flush() {
        runCatching { io.submit {}.get(2, java.util.concurrent.TimeUnit.SECONDS) }
    }

    private var lastKey: String? = null
    private var lastAt = 0L

    // A fresh formatter per use: SimpleDateFormat is not thread-safe and this
    // is reached from the writer thread, a crashing thread and the UI.
    private fun timeFormat() = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS Z", Locale.US)

    /** Called from [AppLogger.primeContext]; no I/O. */
    fun prime(context: Context) {
        if (dir != null) return
        // Null-safe on purpose: a stub Context (unit tests) has no filesDir,
        // and File(null, "logs") would quietly mean "./logs".
        val files: File? = runCatching { (context.applicationContext ?: context).filesDir }.getOrNull()
        if (files != null) dir = File(files, "logs")
    }

    @androidx.annotation.VisibleForTesting
    internal fun setDirForTest(d: File?) {
        dir = d
        lastKey = null
        lastAt = 0L
    }

    fun currentFile(): File? = dir?.let { File(it, FILE_NAME) }

    /** Both files, oldest first; only those that exist. */
    fun files(): List<File> {
        val d = dir ?: return emptyList()
        return listOf(File(d, OLD_FILE_NAME), File(d, FILE_NAME)).filter { it.isFile }
    }

    fun totalSize(): Long = files().sumOf { it.length() }

    /** Number of entries in both files (one header line per entry). */
    fun entryCount(): Int = files().sumOf { f ->
        runCatching { f.useLines { lines -> lines.count { it.startsWith(ENTRY_MARK) } } }.getOrDefault(0)
    }

    /** Record an error. Never throws; a no-op until [prime] ran. */
    fun record(category: String, message: String, throwable: Throwable? = null) {
        val d = dir ?: return
        try {
            val now = System.currentTimeMillis()
            val key = category + "\u0000" + message
            synchronized(this) {
                if (key == lastKey && now - lastAt < DEDUPE_WINDOW_MS) return
                lastKey = key
                lastAt = now
            }
            // Off the caller's thread: callers include the main thread (chat
            // reply errors), and this is a disk append.
            io.execute {
                try {
                    val entry = formatEntry(now, "ERROR", category, message, throwable)
                    synchronized(this) { append(d, entry) }
                } catch (t: Throwable) {
                    Log.w(TAG, "record write failed: ${t.message}")
                }
            }
        } catch (t: Throwable) {
            // Must never feed back into AppLogger.error (loop) or crash a caller.
            Log.w(TAG, "record failed: ${t.message}")
        }
    }

    /** Uncaught exception: written synchronously before the process dies. */
    fun recordCrash(thread: Thread, throwable: Throwable) {
        val d = dir ?: return
        try {
            synchronized(this) {
                append(d, formatEntry(System.currentTimeMillis(), "CRASH", "Crash", "Uncaught exception on thread \"${thread.name}\"", throwable))
            }
        } catch (t: Throwable) {
            Log.w(TAG, "recordCrash failed: ${t.message}")
        }
    }

    fun clear() {
        flush()
        clearNow()
    }

    @Synchronized
    private fun clearNow() {
        files().forEach { it.delete() }
        lastKey = null
        lastAt = 0L
    }

    /** Export text: a header, then both files oldest-first. */
    fun exportText(): String = buildString {
        flush()
        appendLine("OAO error log")
        appendLine("Exported: ${timeFormat().format(Date())}")
        appendLine(deviceLine())
        appendLine()
        val fs = files()
        if (fs.isEmpty()) appendLine("(no errors recorded)")
        fs.forEach { f -> runCatching { append(f.readText()) } }
    }

    /**
     * Writes [exportText] to `cacheDir/share/` (a FileProvider root) and
     * returns the file, for the share sheet.
     */
    fun writeExportFile(context: Context): File {
        val out = File(context.cacheDir, "share").also { it.mkdirs() }
        // Only keep the newest export around.
        out.listFiles { f -> f.name.startsWith("oao-error-log-") || f.name.startsWith("oan-error-log-") }?.forEach { it.delete() }
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        return File(out, "oao-error-log-$stamp.txt").also { it.writeText(exportText()) }
    }

    /** Text for the clipboard: the newest [maxChars] of [exportText]. */
    fun clipboardText(maxChars: Int = 100_000): String {
        val all = exportText()
        if (all.length <= maxChars) return all
        return "[older entries cut, newest ${maxChars / 1000}k chars kept]\n" + all.takeLast(maxChars)
    }

    // ── formatting ───────────────────────────────────────────────────────

    internal const val ENTRY_MARK = "=== "

    internal fun formatEntry(
        atMs: Long,
        level: String,
        category: String,
        message: String,
        throwable: Throwable?,
    ): String = buildString {
        append(ENTRY_MARK).append(timeFormat().format(Date(atMs)))
        append(" · ").append(level).append(" · ").append(category.take(60))
        append(" · ").append(versionLabel())
        appendLine(" ===")
        appendLine(deviceLine())
        appendLine(redact(message).let { if (it.length > MAX_MESSAGE_CHARS) it.take(MAX_MESSAGE_CHARS) + " …[cut]" else it })
        if (throwable != null) {
            val sw = StringWriter()
            runCatching { throwable.printStackTrace(PrintWriter(sw)) }
            val st = redact(sw.toString())
            appendLine(if (st.length > MAX_STACK_CHARS) st.take(MAX_STACK_CHARS) + "\n…[stack cut]" else st.trimEnd())
        }
        appendLine()
    }

    private fun versionLabel(): String = runCatching {
        "v${com.ai.assistance.quro.BuildConfig.VERSION_NAME} (${com.ai.assistance.quro.BuildConfig.VERSION_CODE})"
    }.getOrDefault("v?")

    internal fun deviceLine(): String {
        val release = Build.VERSION.RELEASE ?: "?"
        val sdk = Build.VERSION.SDK_INT
        val brand = Build.MANUFACTURER ?: "?"
        val model = Build.MODEL ?: "?"
        return "Android $release (SDK $sdk) · $brand $model"
    }

    private fun append(d: File, text: String) {
        d.mkdirs()
        val f = File(d, FILE_NAME)
        if (f.length() > MAX_FILE_BYTES) {
            val old = File(d, OLD_FILE_NAME)
            old.delete()
            if (!f.renameTo(old)) f.delete()
        }
        f.appendText(text)
    }

    // ── redaction ────────────────────────────────────────────────────────

    private const val MASK = "***"

    /** `Authorization: Bearer xxx` → `Bearer ***` (scheme kept). */
    // The value must contain a digit, so prose ("basic settings") is left alone.
    private val BEARER = Regex("(?i)\\b(Bearer|Basic)\\s+(?=[A-Za-z0-9._~+/=\\-]*[0-9])[A-Za-z0-9._~+/=\\-]{8,}")

    /** Header lines `x-api-key: xxx`, `api-key=xxx`, `Authorization: xxx`. */
    private val SECRET_HEADER = Regex(
        "(?i)\\b(x-api-key|x-goog-api-key|api-key|apikey|authorization|proxy-authorization|cookie|set-cookie)(\\s*[:=]\\s*)((?:Bearer|Basic)\\s+)?[^\\s,;\"']+",
    )

    /** URL query params carrying a key. */
    private val SECRET_QUERY = Regex(
        "(?i)([?&#](?:key|api_key|apikey|access_token|refresh_token|token|client_secret|password|sig|signature)=)[^&#\\s\"']+",
    )

    /** JSON string fields carrying a key. */
    private val SECRET_JSON = Regex(
        "(?i)(\"(?:api_?key|apiKey|access_?token|refresh_?token|id_token|token|client_secret|secret|password|authorization)\"\\s*:\\s*)\"(?:[^\"\\\\]|\\\\.)*\"",
    )

    /** Bare key shapes from the common providers / hosts. */
    private val KEY_SHAPES = listOf(
        Regex("\\bsk-(?:ant-|proj-|or-v1-)?[A-Za-z0-9_\\-]{16,}"),
        Regex("\\bAIza[0-9A-Za-z_\\-]{30,}"),
        Regex("\\b(?:ghp|gho|ghu|ghs|ghr)_[A-Za-z0-9]{20,}"),
        Regex("\\bgithub_pat_[A-Za-z0-9_]{20,}"),
        Regex("\\bxox[abposr]-[A-Za-z0-9\\-]{10,}"),
        Regex("\\bhf_[A-Za-z0-9]{20,}"),
        Regex("\\beyJ[A-Za-z0-9_\\-]{8,}\\.[A-Za-z0-9_\\-]{8,}\\.[A-Za-z0-9_\\-]{8,}"),
    )

    /** Masks credentials in [text]. Pure; safe on any string. */
    fun redact(text: String): String {
        var s = text
        s = BEARER.replace(s) { m -> "${m.groupValues[1]} $MASK" }
        s = SECRET_HEADER.replace(s) { m -> "${m.groupValues[1]}${m.groupValues[2]}${m.groupValues[3]}$MASK" }
        s = SECRET_QUERY.replace(s) { m -> "${m.groupValues[1]}$MASK" }
        s = SECRET_JSON.replace(s) { m -> "${m.groupValues[1]}\"$MASK\"" }
        for (r in KEY_SHAPES) s = r.replace(s, MASK)
        return s
    }
}
