package com.gonpu.engine.catalog

/**
 * 极简 JSON 解析器（仅满足 models.json / 一般结构化数据的读取需求）。
 *
 * 为什么不引第三方库：engine 模块保持零 Android/零反射依赖，便于 JVM 单测与后续复用；
 * 目录清单结构简单，手写解析约 200 行即可覆盖对象/数组/字符串（含转义）/数字/布尔/null。
 */
sealed class Json {
    data object Null : Json()
    data class Bool(val value: Boolean) : Json()
    data class Num(val value: Double) : Json()
    data class Str(val value: String) : Json()
    data class Arr(val items: List<Json>) : Json()
    data class Obj(val fields: Map<String, Json>) : Json()

    fun asStringOrNull(): String? = (this as? Str)?.value
    fun asLongOrNull(): Long? = when (this) {
        is Num -> value.toLong()
        is Str -> value.toLongOrNull()
        else -> null
    }
    fun asBoolOrNull(): Boolean? = (this as? Bool)?.value
    fun asArrayOrNull(): List<Json>? = (this as? Arr)?.items
    fun asObjOrNull(): Map<String, Json>? = (this as? Obj)?.fields

    companion object {
        /** 解析失败抛 [IllegalArgumentException]。 */
        fun parse(text: String): Json {
            val p = Parser(text)
            val v = p.parseValue()
            p.skipWs()
            if (!p.atEnd()) throw IllegalArgumentException("JSON 尾部有多余内容（位置 ${p.pos}）")
            return v
        }
    }

    private class Parser(private val s: String) {
        var pos = 0

        fun atEnd(): Boolean = pos >= s.length

        fun skipWs() {
            while (pos < s.length && s[pos].isWhitespace()) pos++
        }

        private fun fail(msg: String): Nothing = throw IllegalArgumentException("JSON 解析失败（位置 $pos）: $msg")

        fun parseValue(): Json {
            skipWs()
            if (atEnd()) fail("意外结束")
            return when (val c = s[pos]) {
                '{' -> parseObj()
                '[' -> parseArr()
                '"' -> Str(parseString())
                't' -> { expect("true"); Bool(true) }
                'f' -> { expect("false"); Bool(false) }
                'n' -> { expect("null"); Null }
                else -> if (c == '-' || c.isDigit()) parseNum() else fail("非法字符 '$c'")
            }
        }

        private fun expect(word: String) {
            if (pos + word.length > s.length || s.substring(pos, pos + word.length) != word) {
                fail("期望 $word")
            }
            pos += word.length
        }

        private fun parseObj(): Json {
            pos++ // {
            val fields = LinkedHashMap<String, Json>()
            skipWs()
            if (!atEnd() && s[pos] == '}') { pos++; return Obj(fields) }
            while (true) {
                skipWs()
                if (atEnd() || s[pos] != '"') fail("对象键必须是字符串")
                val key = parseString()
                skipWs()
                if (atEnd() || s[pos] != ':') fail("缺少冒号")
                pos++
                fields[key] = parseValue()
                skipWs()
                if (atEnd()) fail("对象未闭合")
                when (s[pos]) {
                    ',' -> pos++
                    '}' -> { pos++; return Obj(fields) }
                    else -> fail("期望 , 或 }")
                }
            }
        }

        private fun parseArr(): Json {
            pos++ // [
            val items = ArrayList<Json>()
            skipWs()
            if (!atEnd() && s[pos] == ']') { pos++; return Arr(items) }
            while (true) {
                items.add(parseValue())
                skipWs()
                if (atEnd()) fail("数组未闭合")
                when (s[pos]) {
                    ',' -> pos++
                    ']' -> { pos++; return Arr(items) }
                    else -> fail("期望 , 或 ]")
                }
            }
        }

        private fun parseString(): String {
            pos++ // "
            val sb = StringBuilder()
            while (true) {
                if (atEnd()) fail("字符串未闭合")
                when (val c = s[pos]) {
                    '"' -> { pos++; return sb.toString() }
                    '\\' -> {
                        pos++
                        if (atEnd()) fail("转义意外结束")
                        when (val e = s[pos]) {
                            '"' -> sb.append('"')
                            '\\' -> sb.append('\\')
                            '/' -> sb.append('/')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                if (pos + 4 >= s.length) fail("\\u 转义不完整")
                                val hex = s.substring(pos + 1, pos + 5)
                                sb.append(hex.toIntOrNull(16)?.toChar() ?: fail("\\u 转义非法"))
                                pos += 4
                            }
                            else -> fail("非法转义 \\$e")
                        }
                        pos++
                    }
                    else -> { sb.append(c); pos++ }
                }
            }
        }

        private fun parseNum(): Json {
            val start = pos
            if (!atEnd() && s[pos] == '-') pos++
            while (!atEnd() && (s[pos].isDigit() || s[pos] in "eE+-.")) pos++
            val text = s.substring(start, pos)
            return text.toDoubleOrNull()?.let { Num(it) } ?: fail("非法数字 '$text'")
        }
    }
}
