package com.ai.assistance.quro.core.novel.room

/**
 * [T-novel-room-model] 成员该用哪个模型（纯函数，单测可测）。
 *
 * - 成员自己选了、而且那个模型还在（没删、没隐藏）：用它。
 * - 没选，或选的已经没了：跟随默认 —— 设了默认模型组就用组，没设就用第一个可用模型。
 * - 一个可用模型都没有：[Target.None]，不动会话。
 */
object RoomModelChoice {

    sealed interface Target {
        data class Entry(val entryId: String) : Target
        data class Group(val groupId: String) : Target
        data object None : Target
    }

    fun resolve(memberEntryId: String?, visibleEntryIds: List<String>, defaultGroupId: String?): Target {
        if (memberEntryId != null && memberEntryId in visibleEntryIds) return Target.Entry(memberEntryId)
        if (defaultGroupId != null) return Target.Group(defaultGroupId)
        return visibleEntryIds.firstOrNull()?.let { Target.Entry(it) } ?: Target.None
    }

    /** 成员选的模型已经不在了（界面上提示「原来选的模型没了，先跟随默认」）。 */
    fun isMissing(memberEntryId: String?, visibleEntryIds: List<String>): Boolean =
        memberEntryId != null && memberEntryId !in visibleEntryIds
}
