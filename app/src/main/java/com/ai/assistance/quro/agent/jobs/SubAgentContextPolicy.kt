package com.ai.assistance.quro.agent.jobs

/**
 * [T-subagent-auto-compact] 子代理的对话快满时，发送前要不要自动压缩。
 *
 * ## 问题
 * 发送前检查到「快满了」时，软件按全局开关 `AutoCompactPrefs` 二选一：开 = 静默压缩再发，
 * 关 = 弹窗问用户。开关**默认关**。子代理背后没有人点弹窗，于是外面再给它发话
 * （助理续跑 / 追加指示）时直接被拒（`context_near_capacity`），任务停在原地。
 * 子代理干到一半的循环内压缩本来就不看这个开关，所以只有「发送前」这一处会卡。
 *
 * ## 主人 2026-12-09 拍板（四选一，选「只给子代理自动压缩」）
 * 子代理一律自动压缩再发，不看全局开关；用户自己的聊天、定时任务、
 * 子代理结果回传主聊天，全部维持原样（开关关着就照旧问人或拒绝）。
 * 摘要用子代理自己当前的模型，不另选。
 */
object SubAgentContextPolicy {

    /**
     * @param autoCompactPref 全局「自动压缩」开关的值
     * @param isHelper 这个会话是不是子代理（`ChatViewModel.isHelper`）
     * @return true = 直接压缩再发；false = 走原来的「问用户」分支
     */
    fun autoCompactBeforeSend(autoCompactPref: Boolean, isHelper: Boolean): Boolean =
        autoCompactPref || isHelper
}
