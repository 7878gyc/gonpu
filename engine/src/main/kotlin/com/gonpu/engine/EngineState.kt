package com.gonpu.engine

/**
 * 引擎状态（对齐 docs/TECH-M0-EngineGateway.md §3.3）。
 *
 * 状态变更经 [EngineFacade.onState] 回调，回调可能来自读线程或恢复线程，
 * UI 层必须自行切回主线程。
 */
sealed interface EngineState {
    data object Unconfigured : EngineState
    data class Launching(val attempt: Int = 1) : EngineState
    data object Warming : EngineState
    data class Ready(val loadMs: Long = 0L) : EngineState
    data class Searching(val startedAtMs: Long) : EngineState
    data class Analyzing(val startedAtMs: Long) : EngineState
    data class Failed(
        val kind: FailureKind,
        val detail: String,
        val canRetry: Boolean = true,
    ) : EngineState

    data object Stopped : EngineState
}

enum class FailureKind {
    SPAWN_FAILED,
    EXITED_EARLY,
    INITIAL_LOAD_TIMEOUT,
    CRASHED,
    UNRESPONSIVE,
    EXITED_UNEXPECTED,
}
