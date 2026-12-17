package com.ai.assistance.quro.ui.novel.graph

import com.ai.assistance.quro.core.novel.graph.RelationKind
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * [T-novel-graph-ai] 关系图布局（纯计算，后台线程跑，JVM 可单测）。
 *
 * 坐标单位是 dp，画的时候再乘缩放。做法：
 * 1. 簇先摆好位置（最大的簇在中间，其余按黄金角往外排），簇内按分量从中心往外排——主角在簇心。
 * 2. 力导向收敛：所有点互斥、有关系的相吸（关系越深拉得越近，敌对只拉一半）、
 *    往自己的簇心收、整体往原点收，每步位移有温度上限，温度逐步降。
 * 3. 最后按半径做碰撞分离，节点和名字不压在一起。
 *
 * 结果确定：同样的输入永远给同样的图（不用随机数），刷新不会乱跳。
 * 传 [previous]（上一版的位置）时是「续算」：老节点从原处出发、温度低，只微调；新节点放在它关系最多的邻居旁边。
 */
object RelationGraphLayout {

    data class Pt(val x: Float, val y: Float)

    private const val GOLDEN = 2.3999631f // 黄金角（弧度）

    /** 往簇心收、往原点收的力度（每 dp 距离）。 */
    private const val CLUSTER_PULL = 0.5f
    private const val CENTER_PULL = 0.14f

    fun compute(model: GraphModel, previous: Map<String, Pt> = emptyMap()): Map<String, Pt> {
        val nodes = model.nodes
        val n = nodes.size
        if (n == 0) return emptyMap()
        val index = HashMap<String, Int>(n)
        nodes.forEachIndexed { i, node -> index[node.id] = i }
        val radius = FloatArray(n) { GraphMetrics.nodeRadius(nodes[it].rank, nodes[it].degree) }
        val cluster = IntArray(n) { nodes[it].cluster }
        val x = FloatArray(n)
        val y = FloatArray(n)

        // ── 1. 起点 ──
        val clusterCount = (cluster.maxOrNull() ?: 0) + 1
        val clusterSize = IntArray(clusterCount)
        cluster.forEach { clusterSize[it]++ }
        val cx = FloatArray(clusterCount)
        val cy = FloatArray(clusterCount)
        val spread = GraphMetrics.IDEAL_EDGE * 1.15f
        for (c in 1 until clusterCount) {
            val r = spread * (sqrt(clusterSize[0].toFloat()) + sqrt(clusterSize[c].toFloat())) * 0.55f * sqrt(c.toFloat()).coerceAtMost(4f)
            cx[c] = r * cos(c * GOLDEN)
            cy[c] = r * sin(c * GOLDEN)
        }
        val slot = IntArray(clusterCount)
        val warm = previous.isNotEmpty()
        val placed = BooleanArray(n)
        for (i in 0 until n) {
            previous[nodes[i].id]?.let { p ->
                x[i] = p.x; y[i] = p.y; placed[i] = true
            }
        }
        val adjacency = Array(n) { ArrayList<Int>() }
        val ea = IntArray(model.edges.size)
        val eb = IntArray(model.edges.size)
        val ew = FloatArray(model.edges.size)
        model.edges.forEachIndexed { k, e ->
            val a = index[e.from] ?: -1
            val b = index[e.to] ?: -1
            ea[k] = a; eb[k] = b
            ew[k] = when (e.kind) {
                RelationKind.ENEMY, RelationKind.RIVAL -> 0.45f
                else -> 0.65f + e.strength * 0.1f
            }
            if (a >= 0 && b >= 0) {
                adjacency[a].add(b); adjacency[b].add(a)
            }
        }
        for (i in 0 until n) {
            if (placed[i]) continue
            val anchor = if (warm) adjacency[i].firstOrNull { placed[it] } else null
            val j = slot[cluster[i]]++
            val h = hash01(nodes[i].id)
            if (anchor != null) {
                val a = h * 2f * PI.toFloat()
                x[i] = x[anchor] + GraphMetrics.IDEAL_EDGE * cos(a)
                y[i] = y[anchor] + GraphMetrics.IDEAL_EDGE * sin(a)
            } else {
                val r = if (j == 0) 0f else GraphMetrics.IDEAL_EDGE * 0.62f * sqrt(j.toFloat())
                x[i] = cx[cluster[i]] + r * cos(j * GOLDEN + h * 0.3f)
                y[i] = cy[cluster[i]] + r * sin(j * GOLDEN + h * 0.3f)
            }
            placed[i] = true
        }
        if (n == 1) return mapOf(nodes[0].id to Pt(0f, 0f))

        // ── 2. 力导向 ──
        val k = GraphMetrics.IDEAL_EDGE
        val k2 = k * k
        val iterations = when {
            n <= 80 -> 320
            n <= 200 -> 200
            else -> 120
        }
        val t0 = if (warm) k * 0.25f else k * 0.7f
        val reach = k * 3f
        val dx = FloatArray(n)
        val dy = FloatArray(n)
        val ccx = FloatArray(clusterCount)
        val ccy = FloatArray(clusterCount)
        for (it in 0 until iterations) {
            val temp = t0 * (1f - it.toFloat() / iterations) + 1f
            java.util.Arrays.fill(dx, 0f)
            java.util.Arrays.fill(dy, 0f)
            // 互斥（大节点推得更开）
            for (i in 0 until n) {
                for (j in i + 1 until n) {
                    var ddx = x[i] - x[j]
                    var ddy = y[i] - y[j]
                    var d2 = ddx * ddx + ddy * ddy
                    if (d2 < 0.01f) {
                        // 完全重合：按名字定一个方向推开
                        val a = (hash01(nodes[i].id) - hash01(nodes[j].id) + 0.37f) * 6.28f
                        ddx = cos(a); ddy = sin(a); d2 = 1f
                    }
                    val d = sqrt(d2)
                    val sizeBoost = (radius[i] + radius[j]) / (2f * GraphMetrics.BASE_RADIUS)
                    val sameCluster = cluster[i] == cluster[j]
                    // 远处的点只轻轻推：不然几百个点的斥力叠起来，整张图会越撑越大。
                    val falloff = if (d < reach) 1f else (reach / d) * (reach / d)
                    val f = k2 / d * sizeBoost * falloff * (if (sameCluster) 1f else 1.2f)
                    val fx = ddx / d * f
                    val fy = ddy / d * f
                    dx[i] += fx; dy[i] += fy
                    dx[j] -= fx; dy[j] -= fy
                }
            }
            // 相吸
            for (e in ea.indices) {
                val a = ea[e]; val b = eb[e]
                if (a < 0 || b < 0) continue
                val ddx = x[a] - x[b]
                val ddy = y[a] - y[b]
                val d = max(sqrt(ddx * ddx + ddy * ddy), 0.1f)
                val f = d * d / k * ew[e]
                val fx = ddx / d * f
                val fy = ddy / d * f
                dx[a] -= fx; dy[a] -= fy
                dx[b] += fx; dy[b] += fy
            }
            // 往簇心、往原点收
            java.util.Arrays.fill(ccx, 0f)
            java.util.Arrays.fill(ccy, 0f)
            for (i in 0 until n) { ccx[cluster[i]] += x[i]; ccy[cluster[i]] += y[i] }
            for (c in 0 until clusterCount) {
                if (clusterSize[c] > 0) { ccx[c] /= clusterSize[c]; ccy[c] /= clusterSize[c] }
            }
            for (i in 0 until n) {
                val c = cluster[i]
                dx[i] -= (x[i] - ccx[c]) * CLUSTER_PULL
                dy[i] -= (y[i] - ccy[c]) * CLUSTER_PULL
                dx[i] -= x[i] * CENTER_PULL
                dy[i] -= y[i] * CENTER_PULL
            }
            // 位移限速
            for (i in 0 until n) {
                val len = sqrt(dx[i] * dx[i] + dy[i] * dy[i])
                if (len > 0f) {
                    val s = min(len, temp) / len
                    x[i] += dx[i] * s
                    y[i] += dy[i] * s
                }
            }
        }

        // ── 3. 碰撞分离（留出名字的位置） ──
        repeat(24) {
            var moved = false
            for (i in 0 until n) {
                for (j in i + 1 until n) {
                    val ddx = x[j] - x[i]
                    val ddy = y[j] - y[i]
                    val d = sqrt(ddx * ddx + ddy * ddy)
                    val need = radius[i] + radius[j] + GraphMetrics.NODE_GAP
                    if (d < need) {
                        val push = (need - d) / 2f + 0.01f
                        val ux = if (d > 0.01f) ddx / d else 1f
                        val uy = if (d > 0.01f) ddy / d else 0f
                        x[i] -= ux * push; y[i] -= uy * push
                        x[j] += ux * push; y[j] += uy * push
                        moved = true
                    }
                }
            }
            if (!moved) return@repeat
        }

        // 居中：续算时不挪（老节点别整体漂），新算的把重心放回原点。
        var mx = 0f
        var my = 0f
        if (!warm) {
            for (i in 0 until n) { mx += x[i]; my += y[i] }
            mx /= n; my /= n
        }
        val out = LinkedHashMap<String, Pt>(n)
        for (i in 0 until n) {
            val px = x[i] - mx
            val py = y[i] - my
            out[nodes[i].id] = Pt(if (px.isFinite()) px else 0f, if (py.isFinite()) py else 0f)
        }
        return out
    }

    /** 一组点的外框（含节点半径）：left, top, right, bottom。 */
    fun bounds(model: GraphModel, pos: Map<String, Pt>): FloatArray? {
        if (pos.isEmpty()) return null
        var l = Float.MAX_VALUE; var t = Float.MAX_VALUE; var r = -Float.MAX_VALUE; var b = -Float.MAX_VALUE
        model.nodes.forEach { node ->
            val p = pos[node.id] ?: return@forEach
            val rad = GraphMetrics.nodeRadius(node.rank, node.degree) + GraphMetrics.LABEL_ALLOWANCE
            l = min(l, p.x - rad); t = min(t, p.y - rad)
            r = max(r, p.x + rad); b = max(b, p.y + rad + GraphMetrics.LABEL_ALLOWANCE)
        }
        return if (l == Float.MAX_VALUE) null else floatArrayOf(l, t, r, b)
    }

    /** 名字 → [0,1) 的稳定小数（FNV-1a）。 */
    internal fun hash01(s: String): Float {
        var h = 0x811c9dc5.toInt()
        for (ch in s) {
            h = h xor ch.code
            h *= 0x01000193
        }
        return ((h ushr 8) and 0xFFFF) / 65536f
    }
}
