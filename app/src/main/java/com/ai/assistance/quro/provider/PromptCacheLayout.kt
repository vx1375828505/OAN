package com.ai.assistance.quro.provider

/**
 * [T-prompt-cache-split] 系统提示分两段：前面是「每次都一样」的（人设、工具说明、技能、总管模式、
 * 本书规矩、MCP、长期记忆），后面是「随时会变」的（日期、协作动态留言、当天记忆）。
 *
 * 为什么：接 Claude 时，系统提示原来整段只在末尾打一个缓存标记，中间任何一个字变了
 * （比如你在协作动态里留了句话），整段都要重新按全价算。现在缓存标记打在固定段末尾，
 * 后面那段变了，前面的人设和本书规矩照样命中缓存（缓存读取约为原价的十分之一）。
 *
 * 不加新的缓存标记（Claude 一次请求最多 4 个，原来已用满：最后一个工具、系统提示、最近两条用户消息），
 * 只是把系统提示那一个挪到固定段末尾。其他模型（OpenAI / DeepSeek 等按前缀自动缓存）也受益：变动的都在最后。
 */
object PromptCacheLayout {

    /** 变动段的开头。ChatViewModel 拼系统提示时固定段之后紧接着写它。 */
    const val VOLATILE_HEADER = "\n\nRuntime context:\n"

    /**
     * 拆成（固定段, 变动段）。变动段从 [VOLATILE_HEADER] 开始（含）；找不到就整段算固定段、变动段为 null。
     * 取最后一次出现的位置：固定段里（比如本书规矩原文）碰巧有同样的字，也不会拆错到前面去。
     */
    fun split(prompt: String): Pair<String, String?> {
        val i = prompt.lastIndexOf(VOLATILE_HEADER)
        if (i <= 0) return prompt to null
        val stable = prompt.substring(0, i)
        val volatile = prompt.substring(i).trimStart('\n')
        return if (stable.isBlank() || volatile.isBlank()) prompt to null else stable to volatile
    }
}
