package com.gonpu.engine.game

import com.gonpu.engine.coord.Coord

/** 棋子颜色（0 空 / 1 黑 / 2 白，与 UI 的 Int 编码一致）。 */
enum class Stone(val code: Int, val gtp: Char) {
    EMPTY(0, ' '),
    BLACK(1, 'B'),
    WHITE(2, 'W');

    val opponent: Stone get() = if (this == BLACK) WHITE else BLACK

    companion object {
        fun of(code: Int): Stone = when (code) {
            1 -> BLACK
            2 -> WHITE
            else -> EMPTY
        }
    }
}

/** 一手棋记录（passed/resign 用 [vertex] 原样记录；captured 为提子数）。 */
data class PlayedMove(val color: Stone, val vertex: String, val captured: Int = 0)

sealed interface PlayResult {
    data class Ok(val move: PlayedMove) : PlayResult
    data class Illegal(val reason: String) : PlayResult
}

/** 棋盘只读快照（给 UI 用）。cells 为 size*size，行优先，左上角 = 0。 */
data class BoardSnapshot(
    val size: Int,
    val cells: List<Int>,
    val toMove: Stone,
    val lastX: Int,
    val lastY: Int,
    val blackCaptured: Int,
    val whiteCaptured: Int,
    val moveCount: Int,
)

/**
 * 19 路围棋规则（M1 版）：
 *  - 禁止自杀、禁止撞已有棋子；
 *  - 采用**位置超级劫**（positional superko，中国规则口径）：落子后全盘局面不得与历史任一局面重复；
 *  - pass 合法且重复局面不受限；
 *  - 支持悔棋（每手保存完整快照，撤销即恢复）。
 *
 * 不处理：计时、数子终局判定（终局界面后续补）、让子（v1.0 后续）。
 * 线程不安全：调用方需自行串行化（ViewModel 用 Mutex 保护）。
 */
class GoGame(val size: Int = 19) {

    private val area = size * size
    private val board = IntArray(area)

    private var toMove: Stone = Stone.BLACK
    private var blackCaptured = 0
    private var whiteCaptured = 0
    private var lastX = -1
    private var lastY = -1

    private val history = ArrayList<PlayedMove>()
    private val positions = ArrayList<String>()
    private val undoStack = ArrayList<UndoEntry>()

    private class UndoEntry(
        val board: IntArray,
        val toMove: Stone,
        val blackCaptured: Int,
        val whiteCaptured: Int,
        val lastX: Int,
        val lastY: Int,
        val positionsSize: Int,
        val move: PlayedMove,
    )

    init {
        positions.add(positionKey())
    }

    val sideToMove: Stone get() = toMove
    val moveCount: Int get() = history.size
    val moves: List<PlayedMove> get() = history

    fun snapshot(): BoardSnapshot = BoardSnapshot(
        size = size,
        cells = board.toList(),
        toMove = toMove,
        lastX = lastX,
        lastY = lastY,
        blackCaptured = blackCaptured,
        whiteCaptured = whiteCaptured,
        moveCount = history.size,
    )

    /** 当前行棋方在 (x, y) 落子。 */
    fun play(x: Int, y: Int): PlayResult = playAt(x, y, toMove)

    private fun playAt(x: Int, y: Int, color: Stone): PlayResult {
        if (x !in 0 until size || y !in 0 until size) return PlayResult.Illegal("坐标超出棋盘")
        val idx = y * size + x
        if (board[idx] != 0) return PlayResult.Illegal("该点已有棋子")

        val entry = UndoEntry(
            board = board.copyOf(),
            toMove = toMove,
            blackCaptured = blackCaptured,
            whiteCaptured = whiteCaptured,
            lastX = lastX,
            lastY = lastY,
            positionsSize = positions.size,
            move = PlayedMove(color, Coord.toGtp(x, y), 0),
        )

        val opp = color.opponent
        board[idx] = color.code

        // 提掉相邻无气的对方棋块
        var captured = 0
        val seen = BooleanArray(area)
        for ((nx, ny) in neighbors(x, y)) {
            val nIdx = ny * size + nx
            if (board[nIdx] == opp.code && !seen[nIdx]) {
                val group = groupAndLiberties(nIdx, seen)
                if (group.liberties == 0) {
                    for (gIdx in group.stones) board[gIdx] = 0
                    captured += group.stones.size
                }
            }
        }

        // 自身无气 = 自杀
        val ownSeen = BooleanArray(area)
        val own = groupAndLiberties(idx, ownSeen)
        if (own.liberties == 0) {
            // 恢复被提的对方子（如果有）
            System.arraycopy(entry.board, 0, board, 0, area)
            return PlayResult.Illegal("禁着点（自杀）")
        }

        // 位置超级劫
        val key = positionKey()
        if (positions.contains(key)) {
            System.arraycopy(entry.board, 0, board, 0, area)
            return PlayResult.Illegal("打劫/同形再现，此处暂不可落子")
        }

        if (color == Stone.BLACK) blackCaptured += captured else whiteCaptured += captured
        positions.add(key)
        lastX = x
        lastY = y
        toMove = color.opponent
        val move = PlayedMove(color, Coord.toGtp(x, y), captured)
        history.add(move)
        entry.let {
            // 记录含 captured 的最终一手
            undoStack.add(
                UndoEntry(
                    it.board, it.toMove, it.blackCaptured, it.whiteCaptured,
                    it.lastX, it.lastY, it.positionsSize, move,
                ),
            )
        }
        return PlayResult.Ok(move)
    }

    /** 当前行棋方停一手（pass）。总是合法。 */
    fun pass(): PlayedMove {
        val move = PlayedMove(toMove, "pass", 0)
        undoStack.add(
            UndoEntry(
                board.copyOf(), toMove, blackCaptured, whiteCaptured,
                lastX, lastY, positions.size, move,
            ),
        )
        history.add(move)
        lastX = -1
        lastY = -1
        toMove = toMove.opponent
        return move
    }

    /** 撤销最后一手；无棋可撤返回 false。 */
    fun undo(): Boolean {
        val e = undoStack.removeLastOrNull() ?: return false
        System.arraycopy(e.board, 0, board, 0, area)
        toMove = e.toMove
        blackCaptured = e.blackCaptured
        whiteCaptured = e.whiteCaptured
        lastX = e.lastX
        lastY = e.lastY
        while (positions.size > e.positionsSize) positions.removeAt(positions.size - 1)
        history.removeAt(history.size - 1)
        return true
    }

    /** 按 GTP 走子字符串应用（供复盘/同步测试用；"pass" 合法）。 */
    fun playVertex(vertex: String): PlayResult {
        if (vertex.equals("pass", ignoreCase = true)) {
            return PlayResult.Ok(pass())
        }
        val p = Coord.fromGtp(vertex) ?: return PlayResult.Illegal("非法坐标: $vertex")
        return play(p.first, p.second)
    }

    /**
     * 摆初始棋子（让子/摆子用）：只写棋盘、不记历史；随后由 [sideToMove] 指定的行棋方落子。
     * 会重置劫历史与悔棋栈（这些棋子不可被 undo 撤掉）。
     */
    fun setupStones(points: List<Pair<Int, Int>>, stone: Stone = Stone.BLACK, nextToMove: Stone = stone.opponent) {
        for ((x, y) in points) {
            if (x in 0 until size && y in 0 until size) board[y * size + x] = stone.code
        }
        toMove = nextToMove
        lastX = -1
        lastY = -1
        undoStack.clear()
        history.clear()
        positions.clear()
        positions.add(positionKey())
    }

    /** 测试用：直接摆子（不记历史、不切回合、重置劫历史）。 */
    internal fun setStoneForTest(x: Int, y: Int, stone: Stone) {
        board[y * size + x] = stone.code
        positions.clear()
        positions.add(positionKey())
        undoStack.clear()
        history.clear()
    }

    internal fun setToMoveForTest(stone: Stone) {
        toMove = stone
    }

    /** 清空全部状态。 */
    fun reset() {
        board.fill(0)
        toMove = Stone.BLACK
        blackCaptured = 0
        whiteCaptured = 0
        lastX = -1
        lastY = -1
        history.clear()
        undoStack.clear()
        positions.clear()
        positions.add(positionKey())
    }

    // ------------------------------------------------------------ 内部工具

    private fun positionKey(): String {
        val chars = CharArray(area)
        for (i in 0 until area) chars[i] = ('0' + board[i])
        return String(chars)
    }

    private fun neighbors(x: Int, y: Int): List<Pair<Int, Int>> {
        val out = ArrayList<Pair<Int, Int>>(4)
        if (x > 0) out.add((x - 1) to y)
        if (x < size - 1) out.add((x + 1) to y)
        if (y > 0) out.add(x to (y - 1))
        if (y < size - 1) out.add(x to (y + 1))
        return out
    }

    private class Group(val stones: List<Int>, val liberties: Int)

    private fun groupAndLiberties(startIdx: Int, seen: BooleanArray): Group {
        val color = board[startIdx]
        val stones = ArrayList<Int>(4)
        val stack = IntArray(area)
        var top = 0
        stack[top++] = startIdx
        seen[startIdx] = true
        var liberties = 0
        val libertySeen = HashSet<Int>()
        while (top > 0) {
            val idx = stack[--top]
            stones.add(idx)
            val x = idx % size
            val y = idx / size
            for ((nx, ny) in neighbors(x, y)) {
                val nIdx = ny * size + nx
                if (board[nIdx] == 0) {
                    if (libertySeen.add(nIdx)) liberties++
                } else if (board[nIdx] == color && !seen[nIdx]) {
                    seen[nIdx] = true
                    stack[top++] = nIdx
                }
            }
        }
        return Group(stones, liberties)
    }
}
