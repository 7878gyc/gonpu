package com.gonpu.engine.game

import com.gonpu.engine.analyze.MoveInfo
import com.gonpu.engine.coord.Coord
import kotlin.math.roundToInt

/** 落子树列表行（给「落子树」面板展示用）。 */
data class TreeRow(
    val id: Int,
    val depth: Int,
    val color: Stone,
    val vertex: String,
    /** 该节点黑方胜率（0..1）；无分析为 null。 */
    val blackWinrate: Float?,
    val isOnCurrentPath: Boolean,
    val isCurrent: Boolean,
    val hasBranch: Boolean,
)

/** 落子树图形布局节点（坐标单位为 dp 数值，UI 按密度缩放；算法与 zhizi-web MoveTree 一致）。 */
data class TreeLayoutNode(
    val id: Int,
    val x: Float,
    val y: Float,
    val parentId: Int,
    val branchIndex: Int,
    val moveNumber: Int,
    val color: Stone,
    val vertex: String,
    val isCurrent: Boolean,
    val isMainBranch: Boolean,
    val isOnCurrentPath: Boolean,
)

data class TreeLayoutEdge(val fromId: Int, val toId: Int, val isMainBranch: Boolean)

data class TreeLayout(
    val nodes: List<TreeLayoutNode>,
    val edges: List<TreeLayoutEdge>,
    val width: Float,
    val height: Float,
)

/** 某节点上记录的一次分析快照（行棋方视角；导出 SGF 的 LZ/WV/DM 用）。 */
data class NodeAnalysis(
    val winrateStm: Float? = null,
    val scoreLeadStm: Float? = null,
    val visits: Int? = null,
    val candidates: List<MoveInfo> = emptyList(),
)

/** 棋谱树节点。root 的 id=0、color=EMPTY、vertex=""。 */
class GameNode(
    val id: Int,
    val parent: Int,
    val color: Stone,
    val vertex: String,
    val children: MutableList<Int> = mutableListOf(),
    var comment: String? = null,
    var analysis: NodeAnalysis? = null,
)

/**
 * 分析用棋谱树（SGF 结构）：
 *  - 支持分支（同一父节点多个子节点）、导航（父/首子/兄弟分支/首尾）；
 *  - 节点可挂分析快照（胜率/目差/visits/候选），导出 SGF 时写 LizzieYzy 兼容的
 *    LZ[]（KataGo 风格头部 + 候选）、WV[]（白胜率）、DM[]（黑目差）以及人类可读 C[]；
 *  - 解析 SGF 时读取着法树、分支、注释，以及 WV/DM/LZ 头部（胜率/visits）用于回放曲线。
 */
class GameTree {

    private var nextId = 1
    private val nodeMap = HashMap<Int, GameNode>()

    val root: GameNode = GameNode(0, -1, Stone.EMPTY, "")
    var currentId: Int = 0
        private set

    init {
        nodeMap[0] = root
    }

    // ------------------------------------------------------------ 查询

    fun get(id: Int): GameNode = nodeMap.getValue(id)
    fun currentNode(): GameNode = get(currentId)
    fun nodeCount(): Int = nodeMap.size

    /** 当前节点轮到谁行棋：root 为黑，其余为落子方的对手。 */
    fun colorToMove(): Stone {
        val c = currentNode().color
        return if (c == Stone.EMPTY) Stone.BLACK else c.opponent
    }

    fun depth(id: Int = currentId): Int = pathIds(id).size - 1

    fun pathIds(id: Int = currentId): List<Int> {
        val out = ArrayList<Int>()
        var cur: Int? = id
        while (cur != null && cur >= 0) {
            out.add(cur)
            cur = nodeMap[cur]?.parent
        }
        out.reverse()
        return out
    }

    fun pathMoves(id: Int = currentId): List<GameNode> =
        pathIds(id).drop(1).map { get(it) }

    /** 当前节点在兄弟分支中的位置：index（从 1 起）/ count。 */
    fun branchPos(): Pair<Int, Int> {
        val cur = currentNode()
        if (cur.parent < 0) return 1 to 1
        val sibs = get(cur.parent).children
        val idx = sibs.indexOf(currentId)
        return (idx + 1).coerceAtLeast(1) to sibs.size.coerceAtLeast(1)
    }

    /** 从当前局面重放出的棋盘快照（给 UI 画棋盘用）。 */
    fun position(id: Int = currentId): BoardSnapshot {
        val g = GoGame()
        for (n in pathMoves(id)) {
            if (n.vertex.equals("pass", true)) g.pass() else g.playVertex(n.vertex)
        }
        return g.snapshot()
    }

    /**
     * 深度优先展开整棵树（先走第一个子节点=主线，再走兄弟分支），用于「落子树」列表。
     * 最多返回 [maxRows] 行。
     */
    fun treeRows(maxRows: Int = 200): List<TreeRow> {
        val path = pathIds().toHashSet()
        val out = ArrayList<TreeRow>()
        fun blackWinrate(n: GameNode): Float? {
            val w = n.analysis?.winrateStm ?: return null
            val side = if (n.color == Stone.EMPTY) Stone.BLACK else n.color.opponent
            return if (side == Stone.WHITE) 1f - w else w
        }
        fun dfs(id: Int, depth: Int) {
            if (out.size >= maxRows) return
            val n = get(id)
            out.add(
                TreeRow(
                    id = n.id,
                    depth = depth,
                    color = n.color,
                    vertex = n.vertex,
                    blackWinrate = blackWinrate(n),
                    isOnCurrentPath = n.id in path,
                    isCurrent = n.id == currentId,
                    hasBranch = n.children.size > 1,
                ),
            )
            for (c in n.children) dfs(c, depth + 1)
        }
        for (c in root.children) dfs(c, 1)
        return out
    }

    // ------------------------------------------------------------ 编辑

    /** 在 [parentId] 下添加一个子节点（不自动切换 current）。 */
    fun addChild(parentId: Int, color: Stone, vertex: String): GameNode {
        val parent = get(parentId)
        // 已有同色同点的子节点 → 复用（保持树不重复）
        parent.children.firstOrNull { cid ->
            val n = get(cid)
            n.color == color && n.vertex.equals(vertex, ignoreCase = true)
        }?.let { return get(it) }
        val node = GameNode(nextId++, parentId, color, vertex)
        parent.children.add(node.id)
        nodeMap[node.id] = node
        return node
    }

    /**
     * 在当前节点落一手。color 为 null 时按交替（当前行棋方）；返回落子后的节点 id。
     * 若该子节点已存在（同一变化）则直接跳过去。
     */
    fun playAt(vertex: String, color: Stone? = null): Int {
        val c = color ?: colorToMove()
        val child = addChild(currentId, c, vertex)
        currentId = child.id
        return child.id
    }

    fun pass(color: Stone? = null): Int = playAt("pass", color)

    fun goto(id: Int) {
        if (nodeMap.containsKey(id)) currentId = id
    }

    fun undo(): Boolean {
        val p = currentNode().parent
        if (p < 0) return false
        currentId = p
        return true
    }

    fun first() {
        currentId = 0
    }

    fun next(): Boolean {
        val c = currentNode().children.firstOrNull() ?: return false
        currentId = c
        return true
    }

    fun prev(): Boolean = undo()

    fun last(): Boolean {
        var changed = false
        while (true) {
            val c = currentNode().children.firstOrNull() ?: break
            currentId = c
            changed = true
        }
        return changed
    }

    /** 跳到指定层数（距离 root 的步数），截断到不超过主线长度。 */
    fun jumpToDepth(depth: Int) {
        var id = 0
        var d = 0
        while (d < depth) {
            val c = get(id).children.firstOrNull() ?: break
            id = c
            d++
        }
        currentId = id
    }

    fun branchPrev(): Boolean {
        val cur = currentNode()
        if (cur.parent < 0) return false
        val sibs = get(cur.parent).children
        val idx = sibs.indexOf(currentId)
        if (idx <= 0) return false
        currentId = sibs[idx - 1]
        return true
    }

    fun branchNext(): Boolean {
        val cur = currentNode()
        if (cur.parent < 0) return false
        val sibs = get(cur.parent).children
        val idx = sibs.indexOf(currentId)
        if (idx < 0 || idx >= sibs.size - 1) return false
        currentId = sibs[idx + 1]
        return true
    }

    /** 删除当前节点及其子树（root 不可删）。 */
    fun deleteCurrent(): Boolean = deleteNode(currentId)

    /** 删除任意节点及其子树（root 不可删）；若当前节点在被删子树内，回到其父节点。 */
    fun deleteNode(id: Int): Boolean {
        if (id == 0) return false
        val n = nodeMap[id] ?: return false
        val parentId = n.parent
        if (parentId < 0) return false
        val parent = get(parentId)
        if (isInSubtree(currentId, id)) currentId = parentId
        parent.children.remove(id)
        removeSubtree(id)
        return true
    }

    private fun isInSubtree(nodeId: Int, rootId: Int): Boolean {
        var cur: Int? = nodeId
        while (cur != null && cur >= 0) {
            if (cur == rootId) return true
            cur = nodeMap[cur]?.parent
        }
        return false
    }

    /** 节点是否仍存在（用于判断引擎当前同步的节点是否已被删除）。 */
    fun contains(id: Int): Boolean = nodeMap.containsKey(id)

    /**
     * 当前这条线：root → 当前节点，再沿当前节点的首选子节点一直走到叶子。
     * 胜率曲线用它（与 zhizi-web getExtendedLine 一致），点击曲线可跳回任意节点。
     */
    fun extendedLineIds(): List<Int> {
        val out = pathIds(currentId).toMutableList()
        if (out.isEmpty()) return out
        var cur = out.last()
        while (true) {
            val c = get(cur).children.firstOrNull() ?: break
            out.add(c)
            cur = c
        }
        return out
    }

    /**
     * 落子树图形布局（对照 zhizi-web MoveTree）：
     * 主线沿同一行向右延伸，其他分支在下方另起一行（虚线连接）；
     * 返回节点坐标、连线与画布尺寸。
     */
    fun layout(): TreeLayout {
        val nodes = ArrayList<TreeLayoutNode>()
        val edges = ArrayList<TreeLayoutEdge>()
        val path = pathIds(currentId).toHashSet()
        var maxX = 0f
        var maxY = 0f

        fun place(id: Int, x: Float, y: Float, branchIdx: Int, depth: Int) {
            val n = get(id)
            nodes.add(
                TreeLayoutNode(
                    id = id,
                    x = x,
                    y = y,
                    parentId = n.parent,
                    branchIndex = branchIdx,
                    moveNumber = depth,
                    color = n.color,
                    vertex = n.vertex,
                    isCurrent = id == currentId,
                    isMainBranch = branchIdx == 0,
                    isOnCurrentPath = id in path,
                ),
            )
            if (x > maxX) maxX = x
            if (y > maxY) maxY = y

            val kids = n.children
            if (kids.isEmpty()) return
            // 主线延续在同一行
            edges.add(TreeLayoutEdge(id, kids[0], true))
            place(kids[0], x + H_GAP, y, 0, depth + 1)
            // 其他分支在下方另起一行
            for (i in 1 until kids.size) {
                val branchY = maxY + V_GAP + NODE_RADIUS
                edges.add(TreeLayoutEdge(id, kids[i], false))
                place(kids[i], x + H_GAP, branchY, i, depth + 1)
            }
        }

        place(0, PADDING + NODE_RADIUS, PADDING + NODE_RADIUS, 0, 0)
        return TreeLayout(
            nodes = nodes,
            edges = edges,
            width = maxX + NODE_RADIUS + PADDING,
            height = maxY + NODE_RADIUS + PADDING,
        )
    }

    private fun removeSubtree(id: Int) {
        val n = nodeMap[id] ?: return
        for (c in n.children.toList()) removeSubtree(c)
        nodeMap.remove(id)
    }

    fun reset() {
        root.children.clear()
        root.comment = null
        root.analysis = null
        nodeMap.clear()
        nodeMap[0] = root
        currentId = 0
        nextId = 1
    }

    /** 记录分析快照；保留已有更新（visits 更小则忽略，防止旧帧覆盖新帧）。 */
    fun recordAnalysis(id: Int, analysis: NodeAnalysis) {
        val n = nodeMap[id] ?: return
        val old = n.analysis
        if (old != null) {
            val oldV = old.visits ?: -1
            val newV = analysis.visits ?: -1
            if (newV < oldV) return
        }
        n.analysis = analysis
    }

    // ------------------------------------------------------------ SGF 导出

    companion object {
        /** 落子树布局常量（dp 数值，与 zhizi-web MoveTree 一致）。 */
        const val NODE_RADIUS: Float = 14f
        const val H_GAP: Float = 40f
        const val V_GAP: Float = 36f
        const val PADDING: Float = 20f


        fun fromSgf(text: String): GameTree {
            val tree = GameTree()
            val first = SgfCodec.parseFirstTree(text) ?: return tree
            tree.loadParsedRoot(first)
            return tree
        }
    }

    private fun loadParsedRoot(first: SgfCodec.SNode) {
        first.props["C"]?.firstOrNull()?.let { root.comment = it }
        val rootMove = first.extractMove()
        if (rootMove != null) {
            val n = addChild(0, rootMove.first, rootMove.second)
            applyNodeExtras(this, n.id, first)
            for (k in first.children) addSubtree(n.id, k)
        } else {
            // 忽略 AB/AW 等摆子属性（v1.0 仅支持从空盘开始的对局）
            for (k in first.children) addSubtree(0, k)
        }
    }

    private fun applyNodeExtras(tree: GameTree, id: Int, node: SgfCodec.SNode) {
        node.props["C"]?.firstOrNull()?.let { tree.get(id).comment = it }
        val n = tree.get(id)
        val analyzer = parseAnalysisProps(node, if (n.color == Stone.EMPTY) Stone.BLACK else n.color.opponent)
        if (analyzer != null) n.analysis = analyzer
    }

    private fun addSubtree(parentId: Int, first: SgfCodec.SNode) {
        var p = parentId
        var cur: SgfCodec.SNode? = first
        while (cur != null) {
            val mv = cur.extractMove()
            if (mv != null) {
                val n = addChild(p, mv.first, mv.second)
                applyNodeExtras(this, n.id, cur)
                p = n.id
            } else {
                cur.props["C"]?.firstOrNull()?.let { c -> get(p).comment = ((get(p).comment ?: "") + c).trim() }
            }
            val kids = cur.children
            if (kids.isEmpty()) break
            if (kids.size == 1) {
                cur = kids[0]
            } else {
                for (k in kids) addSubtree(p, k)
                cur = null
            }
        }
    }

    /** 解析 WV/DM/LZ 头部（胜率/visits）为节点分析；候选仅在 LZ 里，这里只取头部。 */
    private fun parseAnalysisProps(node: SgfCodec.SNode, sideToMove: Stone): NodeAnalysis? {
        var winrateStm: Float? = null
        var scoreLeadStm: Float? = null
        var visits: Int? = null
        node.props["LZ"]?.firstOrNull()?.let { lz ->
            val tok = lz.trim().split(Regex("\\s+"))
            // 头部：engine winrate% visits [scoreMean] [stdev]
            if (tok.size >= 3) {
                tok[1].toFloatOrNull()?.let { w ->
                    val w01 = (w / 100f).coerceIn(0f, 1f)
                    winrateStm = w01 // 行棋方视角（Lizzie 头部即行棋方胜率）
                }
                tok[2].toIntOrNull()?.let { visits = it }
            }
        }
        node.props["WV"]?.firstOrNull()?.toFloatOrNull()?.let { whiteWr ->
            val wr = whiteWr.coerceIn(0f, 1f)
            if (winrateStm == null) {
                winrateStm = if (sideToMove == Stone.WHITE) wr else 1f - wr
            }
        }
        node.props["DM"]?.firstOrNull()?.toFloatOrNull()?.let { blackLead ->
            scoreLeadStm = if (sideToMove == Stone.BLACK) blackLead else -blackLead
        }
        if (winrateStm == null && scoreLeadStm == null && visits == null) return null
        return NodeAnalysis(winrateStm = winrateStm, scoreLeadStm = scoreLeadStm, visits = visits)
    }

    fun toSgf(
        includeAnalysis: Boolean,
        komi: Double = 7.5,
        app: String = "GoNPU",
        result: String? = null,
        date: String? = null,
        rules: String = "Chinese",
    ): String {
        val sb = StringBuilder(1024)
        writeTree(sb, 0, includeAnalysis, komi, app, isRoot = true, result = result, date = date, rules = rules)
        return sb.toString()
    }

    private fun writeTree(
        sb: StringBuilder,
        startId: Int,
        includeAnalysis: Boolean,
        komi: Double,
        app: String,
        isRoot: Boolean = false,
        result: String? = null,
        date: String? = null,
        rules: String = "Chinese",
    ) {
        sb.append('(')
        var cur = startId
        while (true) {
            writeNode(sb, cur, includeAnalysis, komi, app, isRoot && cur == 0, result, date, rules)
            val kids = get(cur).children
            if (kids.isEmpty()) break
            if (kids.size == 1) {
                cur = kids[0]
                continue
            }
            // 多个分支：每个子节点各自一棵子树
            for (k in kids) writeTree(sb, k, includeAnalysis, komi, app, result = result, date = date, rules = rules)
            break
        }
        sb.append(')')
    }

    private fun writeNode(
        sb: StringBuilder,
        id: Int,
        includeAnalysis: Boolean,
        komi: Double,
        app: String,
        isRoot: Boolean,
        result: String?,
        date: String?,
        rules: String,
    ) {
        val n = get(id)
        sb.append(';')
        if (isRoot) {
            sb.append("GM[1]FF[4]CA[UTF-8]AP[").append(escapeSgf(app)).append("]SZ[19]KM[")
                .append(formatKomi(komi)).append("]RU[").append(escapeSgf(rules)).append(']')
            if (!result.isNullOrBlank()) sb.append("RE[").append(escapeSgf(result)).append(']')
            if (!date.isNullOrBlank()) sb.append("DT[").append(escapeSgf(date)).append(']')
        }
        if (n.color != Stone.EMPTY) {
            sb.append(if (n.color == Stone.BLACK) "B[" else "W[")
            if (!n.vertex.equals("pass", true)) {
                val p = Coord.fromGtp(n.vertex)
                if (p != null) sb.append(Coord.toSgf(p.first, p.second))
            }
            sb.append(']')
        }
        val commentParts = ArrayList<String>()
        n.comment?.takeIf { it.isNotBlank() }?.let { commentParts.add(it) }
        if (includeAnalysis) {
            val a = n.analysis
            if (a != null) {
                val side = if (n.color == Stone.EMPTY) Stone.BLACK else n.color.opponent
                val wr = a.winrateStm
                val sl = a.scoreLeadStm
                // WV：白胜率；DM：黑目差（KataGo 原生属性，便于其他工具识别）
                if (wr != null) {
                    val whiteWr = if (side == Stone.WHITE) wr else 1f - wr
                    sb.append("WV[").append(String.format(java.util.Locale.US, "%.4f", whiteWr)).append(']')
                }
                if (sl != null) {
                    val blackLead = if (side == Stone.BLACK) sl else -sl
                    sb.append("DM[").append(String.format(java.util.Locale.US, "%.1f", blackLead)).append(']')
                }
                // LZ：Lizzie/LizzieYzy 兼容（头部：引擎 行棋方胜率% visits 对手目差 stdev，后跟候选）
                val lz = buildLz(a, side)
                if (lz.isNotEmpty()) {
                    sb.append("LZ[").append(escapeSgf(lz)).append(']')
                    commentParts.add(buildAnalysisComment(a, side, komi))
                }
            }
        }
        if (commentParts.isNotEmpty()) {
            sb.append("C[").append(escapeSgf(commentParts.joinToString("\n"))).append(']')
        }
    }

    private fun buildLz(a: NodeAnalysis, side: Stone): String {
        if (a.winrateStm == null && a.visits == null) return ""
        val wrPct = ((a.winrateStm ?: 0f) * 100f)
        val oppLead = -(a.scoreLeadStm ?: 0f)
        val sb = StringBuilder()
        sb.append("KataGo ")
            .append(String.format(java.util.Locale.US, "%.1f", wrPct)).append(' ')
            .append(a.visits ?: 0).append(' ')
            .append(String.format(java.util.Locale.US, "%.2f", oppLead)).append(' ')
            .append("0.0")
        val cands = a.candidates
            .sortedBy { it.order ?: Int.MAX_VALUE }
            .take(8)
        cands.forEachIndexed { idx, mv ->
            sb.append(if (idx == 0) " move " else " info move ")
            sb.append(mv.move)
            sb.append(" visits ").append(mv.visits ?: 0)
            val candWr = ((mv.winrate ?: 0f) * 10000f).roundToInt()
            sb.append(" winrate ").append(candWr.coerceIn(0, 10000))
            val prior = ((mv.prior ?: 0f) * 10000f).roundToInt()
            sb.append(" prior ").append(prior.coerceIn(0, 10000))
            mv.scoreLead?.let { sb.append(" scoreMean ").append(String.format(java.util.Locale.US, "%.2f", it)) }
            if (mv.pv.isNotEmpty()) {
                sb.append(" pv ").append(mv.pv.joinToString(" "))
            }
        }
        // 行棋方颜色：Lizzie 的候选视角与头部一致；不在 LZ 里显式写，只保留数值
        return sb.toString()
    }

    private fun buildAnalysisComment(a: NodeAnalysis, side: Stone, komi: Double): String {
        val colorName = if (side == Stone.BLACK) "黑" else "白"
        val sb = StringBuilder()
        val wr = a.winrateStm
        if (wr != null) {
            sb.append(colorName).append(' ')
                .append(String.format(java.util.Locale.US, "%.1f", wr * 100f)).append("%\n")
        }
        val sl = a.scoreLeadStm
        if (sl != null) {
            sb.append("Score lead ")
                .append(String.format(java.util.Locale.US, "%+.1f", sl))
                .append(" stdev 0.0\n")
        }
        sb.append("(KataGo / ").append(a.visits ?: 0).append(")\n")
        sb.append("komi ").append(formatKomi(komi))
        return sb.toString()
    }

    private fun escapeSgf(v: String): String {
        val sb = StringBuilder(v.length + 8)
        for (ch in v) {
            when (ch) {
                '\\' -> sb.append("\\\\")
                ']' -> sb.append("\\]")
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    private fun formatKomi(k: Double): String {
        val i = k.toInt()
        return if (k == i.toDouble()) "${i}.5" else k.toString()
    }
}

/** 轻量 SGF 解析器（只处理着法树/变量/属性，足够读写复盘棋谱）。 */
internal object SgfCodec {

    class SNode {
        val props = LinkedHashMap<String, MutableList<String>>()
        val children = ArrayList<SNode>()

        fun extractMove(): Pair<Stone, String>? {
            val b = props["B"]?.firstOrNull()
            val w = props["W"]?.firstOrNull()
            val (color, v) = when {
                b != null -> Stone.BLACK to b
                w != null -> Stone.WHITE to w
                else -> return null
            }
            val raw = v.trim()
            if (raw.isEmpty() || raw.equals("tt", ignoreCase = true)) return color to "pass"
            val p = Coord.fromSgf(raw.lowercase())
                ?: return color to "pass" // 非 19 路/非法坐标按 pass 处理，避免整棵树丢
            return color to Coord.toGtp(p.first, p.second)
        }
    }

    fun parseFirstTree(text: String): SNode? {
        val s = text
        var i = 0
        fun skipWs() {
            while (i < s.length && s[i].isWhitespace()) i++
        }

        fun parseValue(): String {
            // 当前位置为 '['
            i++
            val sb = StringBuilder()
            while (i < s.length) {
                val c = s[i]
                if (c == '\\' && i + 1 < s.length) {
                    sb.append(s[i + 1])
                    i += 2
                    continue
                }
                if (c == ']') {
                    i++
                    break
                }
                sb.append(c)
                i++
            }
            return sb.toString()
        }

        fun parseNode(): SNode {
            val node = SNode()
            i++ // ';'
            while (i < s.length) {
                skipWs()
                if (i >= s.length) break
                val c = s[i]
                if (!(c.isLetter())) break
                val start = i
                while (i < s.length && s[i].isLetter()) i++
                val ident = s.substring(start, i).uppercase()
                skipWs()
                while (i < s.length && s[i] == '[') {
                    val v = parseValue()
                    node.props.getOrPut(ident) { mutableListOf() }.add(v)
                    skipWs()
                }
            }
            return node
        }

        fun parseTree(): SNode? {
            skipWs()
            if (i >= s.length || s[i] != '(') {
                // 尝试跳过杂字符找到 '('
                val idx = s.indexOf('(', i)
                if (idx < 0) return null
                i = idx
            }
            if (s[i] != '(') return null
            i++
            skipWs()
            var first: SNode? = null
            var last: SNode? = null
            while (i < s.length) {
                skipWs()
                if (i >= s.length) break
                when (s[i]) {
                    ';' -> {
                        val n = parseNode()
                        if (first == null) {
                            first = n
                            last = n
                        } else {
                            last!!.children.add(n)
                            last = n
                        }
                    }
                    '(' -> {
                        val sub = parseTree() ?: break
                        last?.children?.add(sub)
                    }
                    ')' -> {
                        i++
                        break
                    }
                    else -> i++ // 跳过未知字符
                }
            }
            return first
        }

        return parseTree()
    }
}
