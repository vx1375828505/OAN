package com.ai.assistance.quro.sandbox

import java.util.concurrent.ConcurrentHashMap

/**
 * [T-config-child-no-write] Host-side identity of an offload caller.
 *
 * proot's native_offload extension connects from the tracer process, so
 * [android.net.LocalSocket.getPeerCredentials] names that proot pid. The
 * guest environment is not trusted: a model can unset or rewrite
 * `MINIS_CHAT_SESSION_ID` before `minis-config` runs. The pid is bound
 * when the shell starts and dropped when it exits.
 */
object OffloadSessionBinder {

    sealed class Bound {
        data class Session(val sessionId: String) : Bound()
        object Terminal : Bound()
        object Unknown : Bound()
    }

    private val byPid = ConcurrentHashMap<Int, Bound>()

    fun bindSession(pid: Int, sessionId: String) {
        if (pid > 0 && sessionId.isNotEmpty()) byPid[pid] = Bound.Session(sessionId)
    }

    fun bindTerminal(pid: Int) {
        if (pid > 0) byPid[pid] = Bound.Terminal
    }

    fun unbind(pid: Int) {
        if (pid > 0) byPid.remove(pid)
    }

    fun resolve(pid: Int): Bound = byPid[pid] ?: Bound.Unknown

    /** Android [Process] hides its pid; read the platform field, or -1. */
    fun pidOf(process: Process): Int = runCatching {
        val field = process.javaClass.getDeclaredField("pid")
        field.isAccessible = true
        field.getInt(process)
    }.getOrDefault(-1)

    internal fun clearForTest() = byPid.clear()
}
