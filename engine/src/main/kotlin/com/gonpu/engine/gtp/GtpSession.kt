package com.gonpu.engine.gtp

import com.gonpu.engine.process.ProcessEndpoint
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/** 一条普通 GTP 请求的结果。 */
sealed interface GtpOutcome {
    /** `= ...` 响应；[lines] 不含 `=`/`?` 前缀与结尾空行。 */
    data class Reply(val lines: List<String>) : GtpOutcome {
        val text: String get() = lines.joinToString("\n")
    }

    /** `? ...` 错误响应。 */
    data class Failure(val message: String) : GtpOutcome

    /** 等待响应超时；会话进入不可用状态，调用方应杀进程重启。 */
    data class TimedOut(val command: String, val timeoutMs: Long) : GtpOutcome

    /** 进程退出、写失败、会话损坏等。 */
    data class Broken(val reason: String) : GtpOutcome
}

/** 流式命令（kata-analyze / kata-search_analyze_cancellable）的结束方式。 */
sealed interface StreamEnd {
    /** 正常以空行结束；[terminalLine] 仅在最后一行形如 `play ...` 时给出。 */
    data class Completed(val terminalLine: String?) : StreamEnd

    /** 引擎以 `? ...` 拒绝命令。 */
    data class Failed(val message: String) : StreamEnd

    /** 进程退出 / 连接损坏。 */
    data class Broken(val reason: String) : StreamEnd
}

sealed interface CancelResult {
    /** 流已结束（可能被取消，也可能恰好在取消前自然结束）。 */
    data class Ended(val end: StreamEnd) : CancelResult

    /** 当前没有可取消的流（空闲/普通请求中）。 */
    data object NotActive : CancelResult

    /** 已发送取消，但宽限期内流未结束；调用方应杀进程重启。 */
    data object GraceExpired : CancelResult
}

interface StreamHandle {
    val isActive: Boolean
    fun cancel(graceMs: Long = 500L): CancelResult
}

/**
 * GTP 文本协议客户端（单活动事务模型，见 docs/TECH-M0-EngineGateway.md §3.2 / §5 / §6）。
 *
 * 协议事实（来自引擎源码）：
 *  - 响应首行为 `= ...` 或 `? ...`，以**空行**结束；流式命令的首行是单独的 `=`；
 *  - 不使用 GTP id 前缀；
 *  - 任意输入行（含空行）都会中断正在进行的 analyze 流。
 *
 * 线程模型：所有状态变更在 [lock] 内完成；[onLine]/[onEnd] 回调在释放锁后由读线程调用，
 * 回调内不要长时间阻塞，也不要同步等待其它线程（会与读线程互等）。
 */
class GtpSession(
    private val endpoint: ProcessEndpoint,
    private val exitObserver: ((Int) -> Unit)? = null,
) {

    private val lock = ReentrantLock()
    private val cond = lock.newCondition()

    private var mode = Mode.IDLE
    private var brokenReason: String? = null
    private var exitCode: Int? = null

    // 请求事务
    private var replyLines = ArrayList<String>()
    private var replyIsError = false
    private var markerSeen = false
    private var requestOutcome: GtpOutcome? = null

    // 流事务
    private var streamCallbacks: StreamCallbacks? = null
    private var streamHeaderSeen = false
    private var streamError: String? = null
    private var streamLastLine: String? = null
    private var lastStreamEnd: StreamEnd? = null

    private enum class Mode { IDLE, REQUEST, STREAM }

    private class StreamCallbacks(
        val onLine: (String) -> Unit,
        val onEnd: (StreamEnd) -> Unit,
    )

    init {
        endpoint.setLineListener(
            onStdout = { line -> onStdoutLine(line) },
            onExit = { code -> onEndpointExit(code) },
        )
    }

    // ------------------------------------------------------------------ 对外 API

    /**
     * 发送一条普通命令并等待完整响应。阻塞当前线程，**不得在回调线程内同步调用**。
     * 会话繁忙（有流未结束/另一请求在途）时返回 [GtpOutcome.Broken]，不会排队。
     */
    fun request(command: String, timeoutMs: Long): GtpOutcome {
        if (command.isBlank() || command.indexOf('\n') >= 0 || command.indexOf('\r') >= 0) {
            return GtpOutcome.Failure("invalid command")
        }
        return lock.withLock {
            brokenReason?.let { return GtpOutcome.Broken(it) }
            exitCode?.let { return GtpOutcome.Broken("engine exited (code $it)") }
            if (mode != Mode.IDLE) return GtpOutcome.Broken("session busy")

            mode = Mode.REQUEST
            replyLines = ArrayList()
            replyIsError = false
            markerSeen = false
            requestOutcome = null

            if (!endpoint.writeLine(command)) {
                mode = Mode.IDLE
                brokenReason = "write failed"
                return GtpOutcome.Broken("write failed")
            }

            val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
            while (true) {
                requestOutcome?.let { outcome ->
                    requestOutcome = null
                    return outcome
                }
                exitCode?.let { code ->
                    mode = Mode.IDLE
                    brokenReason = "engine exited (code $code)"
                    return GtpOutcome.Broken("engine exited (code $code)")
                }
                val remaining = deadline - System.nanoTime()
                if (remaining <= 0L) {
                    mode = Mode.IDLE
                    brokenReason = "timeout waiting for '$command'"
                    return GtpOutcome.TimedOut(command, timeoutMs)
                }
                try {
                    cond.awaitNanos(remaining)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    mode = Mode.IDLE
                    brokenReason = "interrupted while waiting for '$command'"
                    return GtpOutcome.Broken("interrupted")
                }
            }
            @Suppress("UNREACHABLE_CODE")
            GtpOutcome.Broken("unreachable")
        }
    }

    /**
     * 启动一条流式命令。成功返回句柄；会话非空闲/已损坏/命令非法时返回 null。
     * 流的每行输出经 [onLine]（不含空行），结束经 [onEnd] 回调一次。
     */
    fun startStream(
        command: String,
        onLine: (String) -> Unit,
        onEnd: (StreamEnd) -> Unit,
    ): StreamHandle? {
        if (command.isBlank() || command.indexOf('\n') >= 0 || command.indexOf('\r') >= 0) return null
        lock.withLock {
            if (brokenReason != null || exitCode != null) return null
            if (mode != Mode.IDLE) return null

            mode = Mode.STREAM
            streamCallbacks = StreamCallbacks(onLine, onEnd)
            streamHeaderSeen = false
            streamError = null
            streamLastLine = null
            lastStreamEnd = null

            if (!endpoint.writeLine(command)) {
                mode = Mode.IDLE
                streamCallbacks = null
                brokenReason = "write failed"
                return null
            }
        }
        return StreamHandleImpl()
    }

    /**
     * 取消当前流（写一个空行）并等待至多 [graceMs]。
     * 仅对 STREAM 有效；返回 [CancelResult.Ended] 时携带真实结束原因。
     */
    fun cancelActive(graceMs: Long): CancelResult = lock.withLock {
        when (mode) {
            Mode.IDLE, Mode.REQUEST -> CancelResult.NotActive
            Mode.STREAM -> {
                if (!endpoint.writeBlankLine()) {
                    return@withLock CancelResult.NotActive
                }
                var remaining = TimeUnit.MILLISECONDS.toNanos(graceMs)
                while (mode == Mode.STREAM && remaining > 0L) {
                    remaining = try {
                        cond.awaitNanos(remaining)
                    } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                        0L
                    }
                }
                if (mode == Mode.STREAM) {
                    CancelResult.GraceExpired
                } else {
                    CancelResult.Ended(lastStreamEnd ?: StreamEnd.Broken("stream ended without result"))
                }
            }
        }
    }

    val isBusy: Boolean get() = lock.withLock { mode != Mode.IDLE }
    val isBroken: Boolean get() = lock.withLock { brokenReason != null || exitCode != null }

    // ------------------------------------------------------------------ 读线程事件

    private fun onStdoutLine(line: String) {
        val action: (() -> Unit)? = lock.withLock { processStdoutLine(line) }
        action?.invoke()
    }

    /** 在持有 [lock] 时调用；返回需要在释放锁后执行的回调动作。 */
    private fun processStdoutLine(line: String): (() -> Unit)? {
        return when (mode) {
            Mode.IDLE -> null
            Mode.REQUEST -> {
                if (!markerSeen) {
                    if (line.isEmpty()) return finishRequest()
                    markerSeen = true
                    val marker = parseMarker(line)
                    replyIsError = marker.first
                    if (marker.second.isNotEmpty()) replyLines.add(marker.second)
                    null
                } else if (line.isEmpty()) {
                    finishRequest()
                } else {
                    replyLines.add(line)
                    null
                }
            }
            Mode.STREAM -> {
                val cb = streamCallbacks ?: return null
                if (!streamHeaderSeen) {
                    streamHeaderSeen = true
                    if (line.isNotEmpty() && line[0] == '?') {
                        streamError = line.substring(1).trimStart()
                    }
                    return null
                }
                if (line.isEmpty()) {
                    val end: StreamEnd = streamError?.let { StreamEnd.Failed(it) }
                        ?: StreamEnd.Completed(streamLastLine?.takeIf { it.startsWith("play ") })
                    mode = Mode.IDLE
                    streamCallbacks = null
                    lastStreamEnd = end
                    cond.signalAll()
                    return { cb.onEnd(end) }
                }
                streamLastLine = line
                { cb.onLine(line) }
            }
        }
    }

    /** 在持有 [lock] 时调用。 */
    private fun finishRequest(): (() -> Unit)? {
        mode = Mode.IDLE
        requestOutcome = if (replyIsError) {
            GtpOutcome.Failure(replyLines.joinToString("\n"))
        } else {
            GtpOutcome.Reply(replyLines.toList())
        }
        cond.signalAll()
        return null
    }

    private fun onEndpointExit(code: Int) {
        val action: (() -> Unit)? = lock.withLock {
            if (exitCode != null) return@withLock null
            exitCode = code
            brokenReason = "engine exited (code $code)"
            var a: (() -> Unit)? = null
            if (mode == Mode.STREAM) {
                val cb = streamCallbacks
                val end = StreamEnd.Broken("engine exited (code $code)")
                mode = Mode.IDLE
                streamCallbacks = null
                lastStreamEnd = end
                if (cb != null) a = { cb.onEnd(end) }
            }
            cond.signalAll()
            a
        }
        action?.invoke()
        exitObserver?.invoke(code)
    }

    private fun parseMarker(line: String): Pair<Boolean, String> = when {
        line.isEmpty() -> false to ""
        line[0] == '?' -> true to line.substring(1).trimStart()
        line[0] == '=' -> false to line.substring(1).trimStart()
        else -> false to line
    }

    private inner class StreamHandleImpl : StreamHandle {
        override val isActive: Boolean
            get() = lock.withLock { mode == Mode.STREAM && streamCallbacks != null }

        override fun cancel(graceMs: Long): CancelResult = cancelActive(graceMs)
    }
}
