package com.ai.assistance.quro.core.novel.graph

/**
 * [T-novel-graph-ai] 关系的大类。关系图的颜色、线型、图例都按大类走，
 * 具体叫法（「青梅竹马」「宿敌」）留在 [NovelRelationship.type] 里当边上的字。
 *
 * - [key] 是落盘与工具参数里的英文键（稳定，不随界面语言变）。
 * - [directed] 有方向的关系（师→徒、上级→下属）画箭头，其余画无向线。
 *
 * 纯 Kotlin，无 Android 依赖，可单测。
 */
enum class RelationKind(val key: String, val zh: String, val directed: Boolean) {
    FAMILY("family", "亲情", false),
    LOVE("love", "爱情", false),
    MENTOR("mentor", "师徒", true),
    FRIEND("friend", "友情", false),
    ALLY("ally", "同盟", false),
    SUPERIOR("superior", "上下级", true),
    RIVAL("rival", "竞争", false),
    ENEMY("enemy", "敌对", false),
    OTHER("other", "其他", false),
    ;

    companion object {
        val KEYS: List<String> = entries.map { it.key }

        fun fromKey(key: String?): RelationKind? {
            val k = key?.trim()?.lowercase().orEmpty()
            if (k.isEmpty()) return null
            return entries.firstOrNull { it.key == k || it.zh == k }
        }

        /**
         * 自由文本的关系叫法 → 大类。顺序有讲究：「情敌」先判竞争，「亲情」先判亲情再判爱情，
         * 「仇」「敌」比「友」先判（「敌友难辨」算敌对）。认不出来归 [OTHER]。
         */
        fun classify(type: String): RelationKind {
            val t = type.trim().lowercase()
            if (t.isEmpty()) return OTHER
            fromKey(t)?.let { return it }
            fun has(vararg words: String) = words.any { t.contains(it) }
            return when {
                has("情敌", "对手", "竞争", "较量", "宿敌对手", "rival") -> RIVAL
                has("仇", "敌", "恨", "杀", "宿怨", "对立", "enemy", "foe") -> ENEMY
                has("亲情", "父", "母", "兄", "弟", "姐", "妹", "家人", "血", "叔", "伯", "姑", "姨", "舅", "祖", "孙", "儿", "女儿", "亲戚", "family") -> {
                    // 「师兄弟」「师姐」是同门，不是血亲。
                    if (has("师")) MENTOR else FAMILY
                }
                has("师", "徒", "传承", "弟子", "mentor") -> MENTOR
                has("上级", "下级", "上下", "下属", "上司", "主仆", "主从", "君臣", "麾下", "部下", "老板", "员工", "效忠", "superior") -> SUPERIOR
                has("恋", "爱", "情侣", "夫", "妻", "暧昧", "倾慕", "婚", "cp", "喜欢", "心上人", "love") -> LOVE
                has("盟", "合作", "同伴", "搭档", "队友", "同僚", "同门", "ally") -> ALLY
                has("友", "朋", "知己", "闺蜜", "伙伴", "friend") -> FRIEND
                else -> OTHER
            }
        }

        /** 显式给了大类就用它，否则按叫法推断。 */
        fun resolve(kindKey: String?, type: String): RelationKind = fromKey(kindKey) ?: classify(type)
    }
}

/**
 * [T-novel-graph-ai] 人物在书里的分量。决定关系图里节点的大小与层级。
 */
enum class PersonRole(val key: String, val zh: String, val rank: Int) {
    PROTAGONIST("protagonist", "主角", 3),
    MAJOR("major", "重要配角", 2),
    SUPPORTING("supporting", "配角", 1),
    MINOR("minor", "路人", 0),
    ;

    companion object {
        fun fromKey(key: String?): PersonRole? {
            val k = key?.trim()?.lowercase().orEmpty()
            if (k.isEmpty()) return null
            entries.firstOrNull { it.key == k || it.zh == k }?.let { return it }
            return when {
                k.contains("主角") || k.contains("男主") || k.contains("女主") -> PROTAGONIST
                k.contains("重要") || k.contains("核心") -> MAJOR
                k.contains("配角") -> SUPPORTING
                k.contains("路人") || k.contains("龙套") || k.contains("次要") -> MINOR
                else -> null
            }
        }
    }
}
