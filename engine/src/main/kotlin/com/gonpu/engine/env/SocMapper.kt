package com.gonpu.engine.env

/**
 * SoC 型号 ↔ Hexagon HTP 版本映射（来源：上游 README 的 HTP/SoC 对照表）。
 */
object SocMapper {

    /** 主型号 → HTP。 */
    private val SOC_TO_HTP: Map<String, Int> = mapOf(
        "SM8350" to 68, "SA8295" to 68, "QCM6490" to 68, "SC7280X" to 68, "SC8280X" to 68,
        "SM8450" to 69, "SM8475" to 69, "SM7450" to 69,
        "SM8550" to 73, "SM8635" to 73, "SC8380XP" to 73, "SA8255" to 73, "QCS9100" to 73,
        "SM8650" to 75, "SA8620" to 75, "SA7255" to 75,
        "SM8750" to 79,
        "SM8850" to 81, "SA8797" to 81, "SC8480XP" to 81,
    )

    private val SOC_TOKEN = Regex("(?i)\\b((?:SM|SA|QCM|QCS|SC)\\d{4}[A-Z]*)")

    /**
     * 从候选字符串（Build.SOC_MODEL / SOC_MANUFACTURER / HARDWARE / BOARD / cpuinfo 行）
     * 中按顺序提取第一个 SoC 型号；找不到返回 null。
     */
    fun extractSoc(vararg candidates: String?): String? {
        for (c in candidates) {
            if (c.isNullOrBlank()) continue
            val m = SOC_TOKEN.find(c) ?: continue
            return m.groupValues[1].uppercase()
        }
        return null
    }

    /** SoC 型号（大小写不敏感）→ HTP 版本；未知返回 null。 */
    fun htpVersionForSoc(soc: String?): Int? {
        val key = soc?.trim()?.uppercase() ?: return null
        SOC_TO_HTP[key]?.let { return it }
        // 允许带后缀（如 SM8550-AB / SM8550-AC）：取 '-' 之前的主体再查
        val trimmed = key.substringBefore('-').trim()
        SOC_TO_HTP[trimmed]?.let { return it }
        // SC 系列带字母后缀时去尾部字母再试（已收录的 SC8380XP 等会先命中）
        val noSuffix = trimmed.trimEnd('A', 'B', 'C', 'D', 'E', 'F', 'G', 'H', 'X')
        return SOC_TO_HTP[noSuffix]
    }

    /** 支持的 HTP 版本集合（用于展示/校验）。 */
    val KNOWN_HTP: Set<Int> get() = SOC_TO_HTP.values.toSet()
}
