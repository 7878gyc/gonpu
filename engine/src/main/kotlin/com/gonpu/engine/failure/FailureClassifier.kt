package com.gonpu.engine.failure

/**
 * 把引擎启动失败时的 stderr 尾部与退出码归类为可操作的原因。
 * 仅做文本启发式归因（不依赖日志级别），最终以真机收集样本补充关键词表（见技术方案 §10.2）。
 */
enum class ClassifiedFailure {
    MISSING_RUNTIME,
    HUMAN_PROFILE_REQUIRED,
    BOARD_MISMATCH,
    MODEL_PROBLEM,
    CONFIG_ERROR,
    OUT_OF_MEMORY,
    UNKNOWN,
}

data class FailureVerdict(
    val kind: ClassifiedFailure,
    /** 命中的那条日志（没有则 null）。 */
    val matchedLine: String?,
    val exitCode: Int?,
    val hint: String,
)

object FailureClassifier {

    private val RUNTIME_PATTERNS = listOf(
        "dlopen failed", "cannot locate symbol", "library \"lib", "libsnpe", "libqnn",
        "libtensorflowlite", "libcdsprpc", "libhta", "is not found", "library not found",
        "failed to load", "unsatisfiedlinkerror",
    )
    private val HUMAN_PATTERNS = listOf("humanslprofile", "sgfmetadata is required", "human sl model")
    private val BOARD_PATTERNS = listOf("nnxlen", "nnylen", "is larger than", "board size", "boardsize")
    private val MODEL_PATTERNS = listOf(
        "could not open", "failed to open", "no such file", "failed to read",
        "could not read", "unrecognized", "bad model", "model file",
    )
    private val CONFIG_PATTERNS = listOf(
        "failed to parse", "could not parse", "unknown config", "config error",
        "could not parse config", "unrecognized config",
    )
    private val OOM_PATTERNS = listOf("out of memory", "bad_alloc", "outofmemory", "cannot allocate")

    fun classify(stderrTail: List<String>, exitCode: Int? = null): FailureVerdict {
        val tail = stderrTail.filter { it.isNotBlank() }
        fun find(patterns: List<String>): String? {
            for (line in tail.asReversed()) {
                val lower = line.lowercase()
                if (patterns.any { lower.contains(it) }) return line.trim().take(300)
            }
            return null
        }

        find(RUNTIME_PATTERNS)?.let {
            return FailureVerdict(
                ClassifiedFailure.MISSING_RUNTIME, it, exitCode,
                "缺少运行库或运行库无法加载：检查 SNPE / QNN / TFLite 相关库与 skel 是否匹配本机 SoC",
            )
        }
        find(HUMAN_PATTERNS)?.let {
            return FailureVerdict(
                ClassifiedFailure.HUMAN_PROFILE_REQUIRED, it, exitCode,
                "该模型需要 humanSLProfile：请在模型详情选择档位后重试",
            )
        }
        find(BOARD_PATTERNS)?.let {
            return FailureVerdict(
                ClassifiedFailure.BOARD_MISMATCH, it, exitCode,
                "模型支持棋盘范围与当前设置不匹配：9 路专用模型只能 9 路，50 路模型需开启 gtpForceMaxNNSize",
            )
        }
        find(MODEL_PATTERNS)?.let {
            return FailureVerdict(
                ClassifiedFailure.MODEL_PROBLEM, it, exitCode,
                "模型文件无法读取或格式不对：请重新导入/下载模型",
            )
        }
        find(CONFIG_PATTERNS)?.let {
            return FailureVerdict(
                ClassifiedFailure.CONFIG_ERROR, it, exitCode,
                "引擎配置有误：请检查规则/参数设置，或导出诊断报告",
            )
        }
        find(OOM_PATTERNS)?.let {
            return FailureVerdict(
                ClassifiedFailure.OUT_OF_MEMORY, it, exitCode,
                "内存不足：关闭其它应用或换更小的模型",
            )
        }
        val lastLine = tail.lastOrNull()?.trim()?.take(300)
        return FailureVerdict(
            ClassifiedFailure.UNKNOWN,
            lastLine,
            exitCode,
            "引擎异常退出（退出码 ${exitCode ?: "未知"}）：查看日志或导出诊断报告",
        )
    }
}
