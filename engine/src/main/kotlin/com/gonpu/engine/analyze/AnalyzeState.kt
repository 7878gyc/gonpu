package com.gonpu.engine.analyze

/**
 * 分析流的状态快照（由 [AnalyzeState] 累积多行 [FrameDelta] 得到）。
 * 所有字段为不可变数据，可直接交给 UI。
 */
data class AnalyzeSnapshot(
    val boardArea: Int = 361,
    val root: RootInfo? = null,
    /** 按 order 升序的全部候选（UI 决定取前 N 个）。 */
    val moves: List<MoveInfo> = emptyList(),
    /** 行棋方视角的所有权（长度 = boardArea）；未收到或非法时为 null。 */
    val ownership: List<Float>? = null,
    val updatedAtMs: Long = 0L,
) {
    val rootVisits: Int? get() = root?.visits
    val rootWinrate: Float? get() = root?.winrate
    val rootScoreLead: Float? get() = root?.scoreLead
}

/**
 * 把逐行解析出的 [FrameDelta] 累积为完整快照：
 * - root / ownership 取最新一次非空值；
 * - moves 每次出现即整组替换（引擎每行给出完整候选列表）；
 * - 线程安全（解析在读线程，快照给 UI 线程）。
 */
class AnalyzeState(private val boardArea: Int = 361) {

    private val lock = Any()
    private var root: RootInfo? = null
    private var moves: List<MoveInfo> = emptyList()
    private var ownership: List<Float>? = null

    fun reset(): Unit = synchronized(lock) {
        root = null
        moves = emptyList()
        ownership = null
    }

    fun apply(delta: FrameDelta, nowMs: Long = System.currentTimeMillis()): AnalyzeSnapshot = synchronized(lock) {
        delta.root?.let { root = it }
        if (delta.moves.isNotEmpty()) moves = delta.moves
        delta.ownership?.let { ownership = it }
        AnalyzeSnapshot(boardArea, root, moves, ownership, nowMs)
    }

    fun snapshot(nowMs: Long = System.currentTimeMillis()): AnalyzeSnapshot = synchronized(lock) {
        AnalyzeSnapshot(boardArea, root, moves, ownership, nowMs)
    }
}
