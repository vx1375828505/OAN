package com.ai.assistance.quro.ui.novel.graph

/**
 * [T-novel-graph-ai] 关系图的尺寸、节奏、动画时长——和 [GraphStyle] 的颜色一起，是关系图样式的唯一来源。
 * 这里只有数字（单位 dp / 毫秒），布局计算也用它，所以单独一个不依赖 Compose 的文件。
 */
object GraphMetrics {

    // ── 节点 ──
    /** 配角的半径；其余分量按倍数放大缩小。 */
    const val BASE_RADIUS = 19f

    /** 分量 0..3（路人..主角）→ 半径。关系越多再略微大一点，最多 +4dp。 */
    fun nodeRadius(rank: Int, degree: Int): Float {
        val base = when (rank.coerceIn(0, 3)) {
            3 -> 31f
            2 -> 24f
            1 -> BASE_RADIUS
            else -> 15f
        }
        return base + min(degree, 8) * 0.5f
    }

    private fun min(a: Int, b: Int) = if (a < b) a else b

    /** 节点之间（外沿）至少留的空：名字要放得下。 */
    const val NODE_GAP = 34f

    /** 名字在节点下方占的高度（算外框时用）。 */
    const val LABEL_ALLOWANCE = 22f

    /** 力导向的理想边长。 */
    const val IDEAL_EDGE = 118f

    /** 主角外圈光环的宽度。 */
    const val PROTAGONIST_RING = 2.5f

    /** 名字字号（sp）：主角大一号。 */
    const val NAME_SIZE = 12f
    const val NAME_SIZE_LEAD = 13.5f

    /** 节点里那个字（名字首字）占半径的比例。 */
    const val GLYPH_RATIO = 0.9f

    // ── 边 ──
    /** 强度 1..5 → 线宽 dp。 */
    fun edgeWidth(strength: Int): Float = 1.1f + (strength.coerceIn(1, 5) - 1) * 0.55f

    /** 曲率：控制点离中点的距离 / 边长。一点点弯，看着不生硬，也让正反两条不会重叠。 */
    const val CURVATURE = 0.12f

    /** 箭头长、宽（dp）。 */
    const val ARROW_LENGTH = 9f
    const val ARROW_WIDTH = 7f

    /** 边上标签字号（sp）、胶囊内边距（dp）。 */
    const val EDGE_LABEL_SIZE = 10.5f
    const val EDGE_LABEL_PAD_H = 6f
    const val EDGE_LABEL_PAD_V = 2.5f

    /** 边标签最多画几个（按强度挑），再多就糊了。 */
    const val EDGE_LABEL_MAX = 140

    // ── 缩放与细节层级 ──
    const val MIN_SCALE = 0.3f
    const val MAX_SCALE = 3.2f

    /** 缩到这个比例以下不画边标签（选中的那个人的边除外）。 */
    const val EDGE_LABEL_MIN_SCALE = 0.8f

    /** 缩到这个比例以下只给主角和重要配角写名字。 */
    const val NAME_MIN_SCALE = 0.55f

    /** 选中某人后，其余的淡到多少。 */
    const val DIM_ALPHA = 0.12f

    // ── 动画（毫秒） ──
    /** 第一次出图：节点一个接一个长出来的间隔，总时长封顶。 */
    const val GROW_STAGGER_MS = 34L
    const val GROW_TOTAL_CAP_MS = 1500L
    const val GROW_NODE_MS = 520L
    const val GROW_EDGE_MS = 420L

    /** 布局变了（AI 写进了新关系）老节点挪到新位置用的时间。 */
    const val MOVE_MS = 650L

    /** 选中 / 取消时淡入淡出。 */
    const val SELECT_MS = 240

    /** 镜头移动（对准某人、看全图）。 */
    const val CAMERA_MS = 520

    /** 惯性滑动的摩擦（越大停得越快）。 */
    const val FLING_FRICTION = 0.5f

    /** 生成时多久看一次图文件有没有变。 */
    const val POLL_MS = 1200L
}
