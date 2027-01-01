package com.gonpu.engine.config

/**
 * 启动引擎所需的全部配置（由上层设置页 + 模型特性生成）。
 * 字段与 docs/PRD.md §4.8 的 cfg 基线一一对应。
 */
data class EngineSettings(
    /** 引擎日志目录（绝对路径；不放模型包目录）。 */
    val logDir: String,
    /** 搜索线程数。 */
    val threads: Int = 2,
    /** 是否开启 pondering。 */
    val pondering: Boolean = false,
    /** 持久化 NN cache 项数的 2 的幂。 */
    val nnCacheSizePowerOfTwo: Int = 18,
    /** 规则预设：Chinese / Japanese / AGA / NewZealand。 */
    val rules: String = "Chinese",
    /** 贴目。 */
    val komi: Double = 7.5,
    /** 分析 PV 最大显示长度。 */
    val analysisPVLen: Int = 10,
    /** 50 路等大棋盘模型强制最大网络尺寸（gtpForceMaxNNSize）。 */
    val forceMaxNNSize: Boolean = false,
    /** humanv0 模型必须提供的 humanSLProfile（如 rank_1d）；其它模型为 null。 */
    val humanProfile: String? = null,
    /** 可选：搜索访问上限（对弈访问数档位）；null 表示不写（分析默认不限量）。 */
    val maxVisits: Int? = null,
    /** 是否把 GTP 通信写入引擎日志（诊断用，默认关）。 */
    val logAllGtpCommunication: Boolean = false,
)

/** 超时阈值（毫秒），集中在 [Timeouts] 便于调试页缩短验证。 */
data class Timeouts(
    /** 首次加载模型的硬超时（HTP online prepare 可能 1–2 分钟）。 */
    val initialLoadMs: Long = 300_000L,
    /** 普通 GTP 请求超时。 */
    val commandMs: Long = 10_000L,
    /** quit 后等待进程自然退出的时间。 */
    val quitMs: Long = 2_000L,
    /** 流无输出的看门狗阈值（具体流可用 max(stallMs, intervalMs * 10)）。 */
    val stallMs: Long = 5_000L,
)
