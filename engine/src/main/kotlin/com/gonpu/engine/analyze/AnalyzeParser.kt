package com.gonpu.engine.analyze

/**
 * `kata-analyze` / `kata-search_analyze_cancellable` 单行输出解析器。
 *
 * 契约见 docs/TECH-M0-EngineGateway.md §8：
 *  - 一行可包含多个 `info …` 段，并以 `rootInfo …`、`ownership …` 结尾；
 *  - 字段按 key 检索，不依赖顺序；未知字段不得导致崩溃；
 *  - `ownership`（行棋方视角）长度必须等于棋盘面积才会被接受；
 *  - `pv` 只保留合法 GTP 走子（坐标 / pass / resign），多余 token 被丢弃。
 */
data class MoveInfo(
    val move: String,
    val order: Int? = null,
    val visits: Int? = null,
    val winrate: Float? = null,
    val scoreLead: Float? = null,
    val prior: Float? = null,
    val utility: Float? = null,
    val lcb: Float? = null,
    val pv: List<String> = emptyList(),
    val pvVisits: List<Int> = emptyList(),
    val isSymmetryOf: String? = null,
)

data class RootInfo(
    val visits: Int? = null,
    val winrate: Float? = null,
    val scoreLead: Float? = null,
    val utility: Float? = null,
)

data class FrameDelta(
    val root: RootInfo? = null,
    val moves: List<MoveInfo> = emptyList(),
    val ownership: List<Float>? = null,
    val ownershipStdev: List<Float>? = null,
) {
    val isEmpty: Boolean
        get() = root == null && moves.isEmpty() && ownership == null && ownershipStdev == null
}

object AnalyzeParser {

    private val SEGMENT_KEYS = setOf("info", "rootInfo", "ownership", "ownershipStdev")

    private val FIELD_KEYS = setOf(
        "move", "visits", "edgeVisits", "winrate", "scoreMean", "scoreStdev", "scoreLead",
        "scoreSelfplay", "prior", "utility", "lcb", "utilityLcb", "weight", "order",
        "isSymmetryOf", "noResultValue", "pv", "pvVisits", "pvEdgeVisits",
        "movesOwnership", "movesOwnershipStdev",
    )

    private val KNOWN_KEYS: Set<String> = SEGMENT_KEYS + FIELD_KEYS

    private val MOVE_TOKEN = Regex("^[A-HJ-T](1[0-9]|[1-9])$")

    /** 解析一行；无法从中得到任何有效信息时返回 null。 */
    fun parse(line: String, boardArea: Int = 361): FrameDelta? {
        val tokens = tokenize(line)
        if (tokens.isEmpty()) return null

        // 1) 预扫描所有已知 key 的位置（pv/ownership 的值里不会出现 key 名）
        val keyIdx = ArrayList<Int>(16)
        for (i in tokens.indices) {
            if (tokens[i] in KNOWN_KEYS) keyIdx.add(i)
        }
        if (keyIdx.isEmpty()) return null

        var root: RootInfo? = null
        val moves = ArrayList<MoveInfo>(8)
        var ownership: List<Float>? = null
        var ownershipStdev: List<Float>? = null

        var mode = MODE_NONE
        var curMove: MoveBuilder? = null
        var curRoot: HashMap<String, String>? = null

        fun flushMove() {
            val builder = curMove ?: return
            curMove = null
            val m = builder.build(moves.size) ?: return
            moves.add(m)
        }

        fun flushRoot() {
            val fields = curRoot ?: return
            curRoot = null
            if (fields.isEmpty()) return
            root = RootInfo(
                visits = fields["visits"]?.toIntOrNull(),
                winrate = fields["winrate"]?.toFloatOrNull()?.coerceIn(0f, 1f),
                scoreLead = fields["scoreLead"]?.toFloatOrNull() ?: fields["scoreMean"]?.toFloatOrNull(),
                utility = fields["utility"]?.toFloatOrNull(),
            )
        }

        // 2) 按段遍历
        for (k in keyIdx.indices) {
            val key = tokens[keyIdx[k]]
            val from = keyIdx[k] + 1
            val to = if (k + 1 < keyIdx.size) keyIdx[k + 1] else tokens.size

            when (key) {
                "info" -> {
                    flushMove()
                    curMove = MoveBuilder()
                    mode = MODE_INFO
                }
                "rootInfo" -> {
                    flushMove()
                    flushRoot()
                    curRoot = HashMap()
                    mode = MODE_ROOT
                }
                "ownership" -> {
                    flushMove()
                    flushRoot()
                    ownership = parseFloats(tokens, from, to, boardArea)
                    mode = MODE_OWNERSHIP
                }
                "ownershipStdev" -> {
                    flushMove()
                    flushRoot()
                    ownershipStdev = parseFloats(tokens, from, to, boardArea)
                    mode = MODE_OWNERSHIP_STDEV
                }
                else -> when (mode) {
                    MODE_INFO -> curMove?.set(key, tokens, from, to)
                    MODE_ROOT -> if (from < to) curRoot?.put(key, tokens[from])
                    // ownership 区间内不应该出现其它 key；忽略
                    else -> Unit
                }
            }
        }
        flushMove()
        flushRoot()

        val delta = FrameDelta(
            root = root,
            moves = moves.sortedBy { it.order ?: Int.MAX_VALUE },
            ownership = ownership,
            ownershipStdev = ownershipStdev,
        )
        return if (delta.isEmpty) null else delta
    }

    // ---------------------------------------------------------------------

    private const val MODE_NONE = 0
    private const val MODE_INFO = 1
    private const val MODE_ROOT = 2
    private const val MODE_OWNERSHIP = 3
    private const val MODE_OWNERSHIP_STDEV = 4

    private fun tokenize(line: String): List<String> {
        val out = ArrayList<String>(64)
        val n = line.length
        var i = 0
        while (i < n) {
            while (i < n && line[i].isWhitespace()) i++
            val s = i
            while (i < n && !line[i].isWhitespace()) i++
            if (i > s) out.add(line.substring(s, i))
        }
        return out
    }

    private fun parseFloats(tokens: List<String>, from: Int, to: Int, expected: Int): List<Float>? {
        if (to - from != expected) return null
        val out = ArrayList<Float>(expected)
        for (i in from until to) {
            val v = tokens[i].toFloatOrNull() ?: return null
            if (!v.isFinite()) return null
            out.add(v)
        }
        return out
    }

    private fun parseInts(tokens: List<String>, from: Int, to: Int): List<Int> {
        val out = ArrayList<Int>(to - from)
        for (i in from until to) {
            val v = tokens[i].toIntOrNull() ?: break
            out.add(v)
        }
        return out
    }

    private fun isMoveToken(token: String): Boolean {
        if (MOVE_TOKEN.matches(token)) return true
        return token.equals("pass", ignoreCase = true) || token.equals("resign", ignoreCase = true)
    }

    private class MoveBuilder {
        var move: String? = null
        var order: Int? = null
        var visits: Int? = null
        var winrate: Float? = null
        var scoreLead: Float? = null
        var prior: Float? = null
        var utility: Float? = null
        var lcb: Float? = null
        var isSymmetryOf: String? = null
        var pv: List<String> = emptyList()
        var pvVisits: List<Int> = emptyList()

        fun set(key: String, tokens: List<String>, from: Int, to: Int) {
            if (from >= to) return
            when (key) {
                "move" -> move = tokens[from]
                "order" -> order = tokens[from].toIntOrNull()
                "visits" -> visits = tokens[from].toIntOrNull()
                "winrate" -> winrate = tokens[from].toFloatOrNull()?.coerceIn(0f, 1f)
                "scoreLead" -> scoreLead = tokens[from].toFloatOrNull()
                "scoreMean" -> if (scoreLead == null) scoreLead = tokens[from].toFloatOrNull()
                "prior" -> prior = tokens[from].toFloatOrNull()
                "utility" -> utility = tokens[from].toFloatOrNull()
                "lcb" -> lcb = tokens[from].toFloatOrNull()
                "isSymmetryOf" -> isSymmetryOf = tokens[from]
                "pv" -> {
                    val pvTokens = ArrayList<String>(to - from)
                    for (i in from until to) {
                        if (isMoveToken(tokens[i])) pvTokens.add(tokens[i])
                    }
                    pv = pvTokens
                }
                "pvVisits" -> pvVisits = parseInts(tokens, from, to)
                // 其它字段（edgeVisits/scoreStdev/utilityLcb/weight/...）暂不消费，也不影响解析
            }
        }

        fun build(fallbackOrder: Int): MoveInfo? {
            val m = move ?: return null
            return MoveInfo(
                move = m,
                order = order ?: fallbackOrder,
                visits = visits,
                winrate = winrate,
                scoreLead = scoreLead,
                prior = prior,
                utility = utility,
                lcb = lcb,
                pv = pv,
                pvVisits = pvVisits,
                isSymmetryOf = isSymmetryOf,
            )
        }
    }
}
