package com.gonpu.engine.process

/**
 * 引擎进程的最小抽象：GtpSession 与 EngineFacade 只依赖本接口，
 * 真实实现为 [EngineProcess]（ProcessBuilder），测试可注入假实现。
 */
interface ProcessEndpoint {
    val isAlive: Boolean
    val pid: Long

    /** 写一行（自动补 `\n` 并 flush）。写入失败/进程已死返回 false。 */
    fun writeLine(line: String): Boolean

    /** 写一个空行（用于取消 kata-analyze / 流式搜索）。 */
    fun writeBlankLine(): Boolean

    fun destroyForcibly()

    /** 注册 stdout 行回调与进程退出回调（退出回调只触发一次，除非重复注册）。 */
    fun setLineListener(onStdout: (String) -> Unit, onExit: (Int) -> Unit)

    /** 注册 stderr 行回调；实现可不支持（默认空实现）。 */
    fun setStderrListener(onStderr: (String) -> Unit) {}
}
