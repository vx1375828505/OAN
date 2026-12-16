package com.ai.assistance.quro.ui.novel.room

/**
 * 群聊新消息浮入的规则（照 Codex Host 的 runningReveal：透明 0→1，往上浮 3px）。
 * 只给「打开房间之后才来的」消息用；打开时已经在的历史消息直接显示，不再一条条浮。
 */
internal object RoomReveal {
    const val DURATION_MS = 220
    const val RISE_DP = 3f

    /**
     * 打开房间时的分界线：最后一条消息的 seq，没有消息记 0。
     * 房间还没读出来（或读到的是上一个房间）返回 null，这时谁都不浮。
     */
    fun baseline(loaded: Boolean, lastSeq: Long?): Long? = if (!loaded) null else lastSeq ?: 0L

    /** 这一条要不要浮入：分界线之后才来的、还没浮过的。 */
    fun shouldAnimate(seq: Long, baseline: Long?, alreadyShown: Boolean): Boolean =
        baseline != null && seq > baseline && !alreadyShown
}
