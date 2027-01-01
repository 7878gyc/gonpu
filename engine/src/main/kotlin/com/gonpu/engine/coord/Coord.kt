package com.gonpu.engine.coord

/**
 * 19×19 坐标工具。
 *
 * 内部坐标：(x = 0..18 从左到右, y = 0..18 从上到下)。
 * GTP 坐标：列 A..T 跳过 I，行 1..19 自下而上（A19 为左上角）。
 * SGF 坐标：a..s，自左上角起（aa 为左上角）。
 */
object Coord {
    const val SIZE = 19

    /** GTP 列字母：A B C D E F G H J K L M N O P Q R S T */
    const val GTP_COLUMNS = "ABCDEFGHJKLMNOPQRST"

    /** 内部坐标 → GTP 坐标（如 (0, 0) → "A19"）。越界抛 IllegalArgumentException。 */
    fun toGtp(x: Int, y: Int): String {
        require(x in 0 until SIZE && y in 0 until SIZE) { "coord out of range: ($x, $y)" }
        return "${GTP_COLUMNS[x]}${SIZE - y}"
    }

    /** GTP 坐标 → 内部坐标；非法/非落子（pass、resign）返回 null。 */
    fun fromGtp(vertex: String): Pair<Int, Int>? {
        val v = vertex.trim().uppercase()
        if (v.length < 2) return null
        val col = GTP_COLUMNS.indexOf(v[0])
        if (col < 0) return null
        val row = v.substring(1).toIntOrNull() ?: return null
        if (row !in 1..SIZE) return null
        return col to (SIZE - row)
    }

    /** 内部坐标 → SGF 坐标（如 (0, 0) → "aa"）。 */
    fun toSgf(x: Int, y: Int): String {
        require(x in 0 until SIZE && y in 0 until SIZE) { "coord out of range: ($x, $y)" }
        return "${'a' + x}${'a' + y}"
    }

    /** SGF 坐标 → 内部坐标；非法返回 null。 */
    fun fromSgf(sgf: String): Pair<Int, Int>? {
        if (sgf.length != 2) return null
        val x = sgf[0] - 'a'
        val y = sgf[1] - 'a'
        if (x !in 0 until SIZE || y !in 0 until SIZE) return null
        return x to y
    }

    /** GTP 坐标是否表示落子（排除 pass/resign 与非法值）。 */
    fun isPlacement(vertex: String): Boolean = fromGtp(vertex) != null
}
