package com.ai.assistance.quro.agent.runtime

/**
 * S5 runtime knobs, all defaulting to the previous behaviour:
 *  - [maxDelegationDepth] 1 keeps “a sub agent cannot delegate” (depth 2 is the
 *    supported opt-in for a parent → child → grandchild chain);
 *  - [maxHops] bounds peer messaging across a delegation chain;
 *  - [maxMessagesPerTurn] bounds how many peer messages one correlation may send.
 */
object AgentRuntimeConfig {

    @Volatile
    var maxDelegationDepth: Int = 1
        set(value) { field = value.coerceIn(1, 4) }

    @Volatile
    var maxHops: Int = 2
        set(value) { field = value.coerceIn(1, 8) }

    @Volatile
    var maxMessagesPerTurn: Int = 8

    /**
     * [T-peer-chat-budget] 主人 12-09 拍板：子代理之间**可以互聊，但一次任务最多 10 条**，
     * 到线必须停手，把结论与未决问题汇报给主代理。
     * 按 correlationId（一次父任务）累计，**不按回合重置**——否则爱聊的代理每回合从 0 开始，
     * 这个上限就形同虚设。
     */
    var maxPeerMessagesPerTask: Int = 10
        set(value) { field = value.coerceIn(1, 64) }

    fun canDelegateFrom(depth: Int): Boolean = depth < maxDelegationDepth

    fun snapshot(): org.json.JSONObject = org.json.JSONObject()
        .put("maxDelegationDepth", maxDelegationDepth)
        .put("maxHops", maxHops)
        .put("maxMessagesPerTurn", maxMessagesPerTurn)
        .put("maxPeerMessagesPerTask", maxPeerMessagesPerTask)
}
