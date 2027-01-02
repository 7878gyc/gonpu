package com.gonpu.app

import kotlin.math.roundToInt

/** 引擎与对局设置（PRD §5.7），持久化在 SharedPreferences；改动按注释在下次启动/新局生效。 */
data class AppSettings(
    /** 贴目（0.5–15.5，步进 0.5）— 新局生效。 */
    val komi: Double = 7.5,
    /** 规则预设：Chinese / Japanese / AGA / NewZealand — 新局生效。 */
    val rules: String = "Chinese",
    /** 玩家执子：1 黑 / 2 白 — 新局生效。 */
    val playerColor: Int = 1,
    /** 让子数 0–9（黑方摆子，白先）— 新局生效。 */
    val handicap: Int = 0,
    /** 双人本地对弈（无 AI，双方轮流落子）。 */
    val twoPlayer: Boolean = false,
    /** AI 强度档位："time"（秒）或 "visits"（访问数）。 */
    val aiMode: String = "time",
    val aiSeconds: Int = 10,
    val aiVisits: Int = 1000,
    /** 分析刷新间隔（ms）：50/100/200/500。 */
    val analyzeIntervalMs: Int = 100,
    /** 候选点显示数量：3–15。 */
    val candidateCount: Int = 5,
    /** 分析默认显示形势（ownership）。 */
    val showOwnership: Boolean = false,
    /** PV 最大长度（cfg analysisPVLen，重启生效）：1–20。 */
    val pvLength: Int = 10,
    /** 搜索线程数（重启生效）：1–8。 */
    val threads: Int = 2,
    /** NN cache 项数的 2 的幂（重启生效）：16–22。 */
    val nnCachePow: Int = 18,
    /** Pondering（重启生效）。 */
    val pondering: Boolean = false,
    /** 首次加载超时秒数（重启生效）：120–600。 */
    val firstLoadTimeoutSec: Int = 300,
    /** 调试页日志显示级别：ERROR / WARN / INFO / ALL（仅 App 侧过滤）。 */
    val logLevel: String = "ERROR",
    /** 模型目录地址（PRD §5.2.3，默认官方源，可在设置页修改）。 */
    val catalogUrl: String = DEFAULT_CATALOG_URL,
    /** 下载源/镜像前缀（替换原地址的 scheme://host；空 = 直连主源）。 */
    val mirrorPrefix: String = "",
) {
    fun normalized(): AppSettings = copy(
        komi = (((komi * 2).roundToInt()) / 2.0).coerceIn(0.5, 15.5),
        rules = if (rules in RULE_PRESETS) rules else "Chinese",
        playerColor = if (playerColor == 2) 2 else 1,
        handicap = handicap.coerceIn(0, 9),
        aiMode = if (aiMode == "visits") "visits" else "time",
        aiSeconds = aiSeconds.coerceIn(1, 60),
        aiVisits = aiVisits.coerceIn(50, 100000),
        analyzeIntervalMs = listOf(50, 100, 200, 500).minByOrNull { kotlin.math.abs(it - analyzeIntervalMs) } ?: 100,
        candidateCount = candidateCount.coerceIn(3, 15),
        pvLength = pvLength.coerceIn(1, 20),
        threads = threads.coerceIn(1, 8),
        nnCachePow = nnCachePow.coerceIn(16, 22),
        firstLoadTimeoutSec = firstLoadTimeoutSec.coerceIn(120, 600),
        logLevel = if (logLevel in LOG_LEVELS) logLevel else "ERROR",
        catalogUrl = catalogUrl.trim().takeIf { it.startsWith("http://") || it.startsWith("https://") }
            ?: DEFAULT_CATALOG_URL,
        mirrorPrefix = mirrorPrefix.trim().takeIf { it.startsWith("http://") || it.startsWith("https://") }
            ?: "",
    )

    companion object {
        /** 默认模型目录（随 GoNPU 仓库维护；可在设置页替换为自己的清单地址）。 */
        const val DEFAULT_CATALOG_URL = "https://raw.githubusercontent.com/7878gyc/gonpu/main/models/models.json"
        val RULE_PRESETS = setOf("Chinese", "Japanese", "AGA", "NewZealand")
        val LOG_LEVELS = setOf("ERROR", "WARN", "INFO", "ALL")
        val INTERVALS_MS = listOf(50, 100, 200, 500)
    }
}
