package com.gonpu.engine

import com.gonpu.engine.analyze.AnalyzeParser
import com.gonpu.engine.analyze.AnalyzeSnapshot
import com.gonpu.engine.analyze.AnalyzeState
import com.gonpu.engine.config.Timeouts
import com.gonpu.engine.gtp.CancelResult
import com.gonpu.engine.gtp.GtpOutcome
import com.gonpu.engine.gtp.GtpSession
import com.gonpu.engine.gtp.StreamEnd
import com.gonpu.engine.gtp.StreamHandle
import com.gonpu.engine.log.LogEntry
import com.gonpu.engine.log.LogLevel
import com.gonpu.engine.log.LogRing
import com.gonpu.engine.log.LogSource
import com.gonpu.engine.process.EngineProcess
import com.gonpu.engine.process.ProcessEndpoint
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/** 启动引擎所需的路径与环境（由 App 层按 Android 目录约定组装）。 */
data class EngineLaunchSpec(
    val enginePath: String,
    val modelPath: String,
    val configPath: String,
    val workDir: String,
    val env: Map<String, String> = emptyMap(),
)

fun interface EndpointFactory {
    /** 创建并启动引擎端点；启动失败抛异常（由 facade 归因为 SPAWN_FAILED）。 */
    fun create(spec: EngineLaunchSpec): ProcessEndpoint
}

/** 生产用工厂：ProcessBuilder 启动 `libkatago.so gtp -model ... -config ...`。 */
class RealEndpointFactory : EndpointFactory {
    override fun create(spec: EngineLaunchSpec): ProcessEndpoint {
        val proc = EngineProcess(
            command = listOf(
                spec.enginePath, "gtp",
                "-model", spec.modelPath,
                "-config", spec.configPath,
            ),
            workDir = File(spec.workDir),
            env = spec.env,
        )
        proc.start()
        return proc
    }
}

/**
 * 引擎门面：把进程生命周期、就绪握手、GTP 会话、分析流解析、崩溃恢复收在一处。
 * UI/调试页只与本类交互（见 docs/TECH-M0-EngineGateway.md §3.4 / §7）。
 *
 * 线程约定：
 *  - [start]/[stop]/[request]/[startAnalyze]/[startSearch]/[cancelActive] 会阻塞调用线程（等待响应），
 *    不能在主线程直接调用，也不能在 [onState]/[onAnalyze]/[onStderr] 回调线程里同步再调；
 *  - 状态与分析回调来自读线程/恢复线程，调用方需自行切回主线程。
 */
class EngineFacade(
    private val factory: EndpointFactory,
    private val timeouts: Timeouts = Timeouts(),
    private val maxAutoRestarts: Int = 2,
) {
    var onState: ((EngineState) -> Unit)? = null
    var onStderr: ((String) -> Unit)? = null
    var onAnalyze: ((AnalyzeSnapshot) -> Unit)? = null
    var onAnalyzeEnd: ((StreamEnd) -> Unit)? = null

    private val lock = ReentrantLock()
    private var currentState: EngineState = EngineState.Unconfigured
    private var endpoint: ProcessEndpoint? = null
    private var session: GtpSession? = null
    private var lastSpec: EngineLaunchSpec? = null
    private var lastLoadMs: Long = 0L
    private var userStopped = false
    private var restartAttempts = 0

    private var analyzeHandle: StreamHandle? = null
    private var searchHandle: StreamHandle? = null

    private val logRing = LogRing(2000)
    private val analyzeState = AnalyzeState(361)
    private val recoveryExec = Executors.newSingleThreadExecutor { r ->
        Thread(r, "engine-recovery").apply { isDaemon = true }
    }

    val state: EngineState get() = lock.withLock { currentState }
    val logs: List<LogEntry> get() = logRing.snapshot()
    val analyze: AnalyzeSnapshot get() = analyzeState.snapshot()

    /** 当前引擎进程 pid；未运行时为 -1。 */
    val pid: Long get() = lock.withLock { endpoint?.pid ?: -1L }

    // ------------------------------------------------------------ 生命周期

    /**
     * 启动引擎并阻塞到就绪（`name` 响应到达 = 模型加载完成）或失败。
     * 首次加载 NPU 模型可能耗时 1–2 分钟，调用方应放到后台线程。
     */
    fun start(spec: EngineLaunchSpec): Boolean {
        lock.withLock {
            restartAttempts = 0
            userStopped = false
        }
        return doStart(spec, attempt = 1)
    }

    /** 停止引擎（先 `quit`，最多等 [Timeouts.quitMs]，否则强杀）。 */
    fun stop() {
        lock.withLock { userStopped = true }
        stopEndpoint()
        setState(EngineState.Stopped)
    }

    /** 释放后台线程；通常在进程退出前/测试 teardown 调用。 */
    fun shutdown() {
        stop()
        recoveryExec.shutdownNow()
    }

    private fun doStart(spec: EngineLaunchSpec, attempt: Int): Boolean {
        stopEndpoint()
        lock.withLock { lastSpec = spec }
        setState(EngineState.Launching(attempt))

        val ep: ProcessEndpoint = try {
            factory.create(spec)
        } catch (e: Exception) {
            setState(EngineState.Failed(FailureKind.SPAWN_FAILED, e.message ?: e.javaClass.simpleName))
            return false
        }
        ep.setStderrListener { line ->
            try {
                logRing.add(LogSource.ENGINE_STDERR, LogRing.classifyLevel(line), line)
                runCatching { onStderr?.invoke(line) }.onFailure {
                    logRing.add(LogSource.APP, LogLevel.WARN, "onStderr callback failed: ${it.message}")
                }
            } catch (_: Throwable) {
                // 消费者异常不能中断 stderr 读取
            }
        }

        val sess = GtpSession(
            endpoint = ep,
            exitObserver = { code -> onProcessExit(ep, code) },
        )
        lock.withLock {
            endpoint = ep
            session = sess
        }

        setState(EngineState.Warming)
        val t0 = System.currentTimeMillis()
        return when (val outcome = sess.request("name", timeouts.initialLoadMs)) {
            is GtpOutcome.Reply -> {
                val loadMs = (System.currentTimeMillis() - t0).coerceAtLeast(0L)
                lock.withLock { lastLoadMs = loadMs }
                analyzeState.reset()
                setState(EngineState.Ready(loadMs))
                logRing.add(LogSource.APP, LogLevel.INFO, "engine ready in $loadMs ms")
                true
            }
            is GtpOutcome.Failure -> {
                failLaunch(ep, FailureKind.EXITED_EARLY, "name rejected: ${outcome.message}")
                false
            }
            is GtpOutcome.TimedOut -> {
                failLaunch(
                    ep,
                    FailureKind.INITIAL_LOAD_TIMEOUT,
                    "no response within ${timeouts.initialLoadMs} ms (model load / HTP compile)",
                )
                false
            }
            is GtpOutcome.Broken -> {
                failLaunch(ep, FailureKind.EXITED_EARLY, outcome.reason)
                false
            }
        }
    }

    private fun failLaunch(ep: ProcessEndpoint, kind: FailureKind, detail: String) {
        try {
            ep.destroyForcibly()
        } catch (_: Exception) {
        }
        lock.withLock {
            if (endpoint === ep) {
                endpoint = null
                session = null
            }
        }
        val stopped = lock.withLock { userStopped }
        if (stopped) setState(EngineState.Stopped) else setState(EngineState.Failed(kind, detail))
    }

    private fun stopEndpoint() {
        val ep = lock.withLock {
            val e = endpoint
            endpoint = null
            session = null
            analyzeHandle = null
            searchHandle = null
            e
        } ?: return
        try {
            ep.writeLine("quit")
        } catch (_: Exception) {
        }
        val deadline = System.nanoTime() + timeouts.quitMs * 1_000_000L
        while (ep.isAlive && System.nanoTime() < deadline) {
            try {
                Thread.sleep(25L)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                break
            }
        }
        if (ep.isAlive) ep.destroyForcibly()
    }

    private fun onProcessExit(ep: ProcessEndpoint, code: Int) {
        var failedState: EngineState? = null
        var recoverSpec: EngineLaunchSpec? = null
        var recoverAttempt = 0
        lock.withLock {
            if (endpoint !== ep) return@withLock
            endpoint = null
            session = null
            analyzeHandle = null
            searchHandle = null
            if (userStopped) return@withLock
            val st = currentState
            // 启动阶段的退出由 doStart 的 request 结果处理；已有 Failed 不重复覆盖
            if (st is EngineState.Launching || st is EngineState.Warming || st is EngineState.Failed) return@withLock
            restartAttempts += 1
            val failed = EngineState.Failed(FailureKind.CRASHED, "engine exited with code $code")
            currentState = failed
            failedState = failed
            if (restartAttempts <= maxAutoRestarts && lastSpec != null) {
                recoverSpec = lastSpec
                recoverAttempt = restartAttempts + 1
            }
        }
        failedState?.let { publishState(it) }
        val spec = recoverSpec
        if (spec != null) {
            logRing.add(
                LogSource.APP, LogLevel.WARN,
                "engine exited unexpectedly; auto-recovering (${recoverAttempt - 1}/$maxAutoRestarts)",
            )
            recoveryExec.execute {
                val stopped = lock.withLock { userStopped }
                if (!stopped) doStart(spec, recoverAttempt)
            }
        }
    }

    // ------------------------------------------------------------ 请求与流

    /** 发一条普通 GTP 命令（阻塞至响应/超时）。 */
    fun request(command: String, timeoutMs: Long = timeouts.commandMs): GtpOutcome {
        val sess = lock.withLock { session } ?: return GtpOutcome.Broken("engine not running")
        return sess.request(command, timeoutMs)
    }

    /**
     * 开始实时分析（`kata-analyze`，不落子）。每帧经 [onAnalyze] 推送。
     * 返回 false 表示引擎忙/未就绪/命令非法。
     */
    fun startAnalyze(
        color: Char,
        intervalMs: Int = 100,
        maxMoves: Int = 5,
        ownership: Boolean = true,
        pvVisits: Boolean = true,
    ): Boolean {
        val sess = lock.withLock { session } ?: return false
        val cmd = try {
            buildAnalyzeCommand("kata-analyze", color, intervalMs, maxMoves, ownership, pvVisits)
        } catch (_: IllegalArgumentException) {
            return false
        }
        analyzeState.reset()
        val handle = sess.startStream(
            command = cmd,
            onLine = { line -> handleAnalyzeLine(line) },
            onEnd = { end ->
                lock.withLock { analyzeHandle = null }
                finishStreamState()
                runCatching { onAnalyzeEnd?.invoke(end) }.onFailure {
                    logRing.add(LogSource.APP, LogLevel.WARN, "onAnalyzeEnd callback failed: ${it.message}")
                }
            },
        ) ?: return false
        if (handle.isActive) {
            lock.withLock { analyzeHandle = handle }
            setState(EngineState.Analyzing(System.currentTimeMillis()))
        }
        return true
    }

    /**
     * AI 思考一手（`kata-search_analyze_cancellable`：带分析流、不落子、可取消）。
     * 结束经 [onEnd] 回调：正常为 `Completed(terminalLine = "play <vertex|pass|resign>")`，
     * 取消为 `Completed("play cancelled")`，进程异常为 `Broken`。
     */
    fun startSearch(
        color: Char,
        intervalMs: Int = 100,
        maxMoves: Int = 5,
        ownership: Boolean = true,
        pvVisits: Boolean = true,
        onEnd: (StreamEnd) -> Unit = {},
    ): Boolean {
        val sess = lock.withLock { session } ?: return false
        val cmd = try {
            buildAnalyzeCommand("kata-search_analyze_cancellable", color, intervalMs, maxMoves, ownership, pvVisits)
        } catch (_: IllegalArgumentException) {
            return false
        }
        analyzeState.reset()
        val handle = sess.startStream(
            command = cmd,
            onLine = { line -> handleAnalyzeLine(line) },
            onEnd = { end ->
                lock.withLock { searchHandle = null }
                finishStreamState()
                runCatching { onEnd(end) }.onFailure {
                    logRing.add(LogSource.APP, LogLevel.WARN, "search onEnd callback failed: ${it.message}")
                }
            },
        ) ?: return false
        if (handle.isActive) {
            lock.withLock { searchHandle = handle }
            setState(EngineState.Searching(System.currentTimeMillis()))
        }
        return true
    }

    /** 取消当前分析/搜索流（写空行并等待终结）。 */
    fun cancelActive(graceMs: Long = 500L): CancelResult {
        val sess = lock.withLock { session } ?: return CancelResult.NotActive
        return sess.cancelActive(graceMs)
    }

    /**
     * 模拟 `kill -9`：直接强杀当前引擎进程（不写 quit）。
     * 用于调试页验证看门狗/崩溃恢复链路；运行中的进程会走 [onProcessExit] → 自动恢复。
     */
    fun killProcessForcibly() {
        val ep = lock.withLock { endpoint } ?: return
        try {
            ep.destroyForcibly()
        } catch (_: Exception) {
        }
    }

    private fun handleAnalyzeLine(line: String) {
        // 解析/累积/回调任何一步异常都不能杀死读线程，否则流会卡死
        val delta = try {
            AnalyzeParser.parse(line)
        } catch (t: Throwable) {
            logRing.add(LogSource.APP, LogLevel.WARN, "analyze parse failed: ${t.message}")
            null
        } ?: return
        val snapshot = try {
            analyzeState.apply(delta)
        } catch (t: Throwable) {
            logRing.add(LogSource.APP, LogLevel.WARN, "analyze apply failed: ${t.message}")
            null
        } ?: return
        runCatching { onAnalyze?.invoke(snapshot) }.onFailure {
            logRing.add(LogSource.APP, LogLevel.WARN, "onAnalyze callback failed: ${it.message}")
        }
    }

    private fun finishStreamState() {
        val st = lock.withLock { currentState }
        if (st is EngineState.Analyzing || st is EngineState.Searching) {
            setState(EngineState.Ready(lastLoadMs))
        }
    }

    // ------------------------------------------------------------ 状态与工具

    private fun setState(newState: EngineState) {
        lock.withLock { currentState = newState }
        publishState(newState)
    }

    private fun publishState(newState: EngineState) {
        logRing.add(LogSource.APP, LogLevel.INFO, "state: $newState")
        runCatching { onState?.invoke(newState) }.onFailure {
            logRing.add(LogSource.APP, LogLevel.ERROR, "onState callback failed: ${it.message}")
        }
    }

    companion object {
        /**
         * 组装 `kata-analyze` / `kata-search_analyze_cancellable` 命令。
         * `intervalMs` 为 UI 毫秒，命令里换算为**厘秒**（100 ms → `10`）。
         */
        fun buildAnalyzeCommand(
            verb: String,
            color: Char,
            intervalMs: Int,
            maxMoves: Int = 5,
            ownership: Boolean = true,
            pvVisits: Boolean = true,
        ): String {
            val c = color.uppercaseChar()
            require(c == 'B' || c == 'W') { "color must be B or W" }
            require(intervalMs in 10..10_000) { "intervalMs out of range 10..10000" }
            require(maxMoves in 1..50) { "maxMoves out of range 1..50" }
            val sb = StringBuilder(64)
            sb.append(verb).append(' ').append(c).append(' ').append(formatIntervalCs(intervalMs))
            // 注意：解析器要求每个 key 后面都跟一个值（布尔只认 true/false），
            // 写成 `rootInfo` 不带值会被判 "Could not parse analyze arguments"。
            sb.append(" rootInfo true")
            if (ownership) sb.append(" ownership true")
            if (pvVisits) sb.append(" pvVisits true")
            sb.append(" maxmoves ").append(maxMoves)
            return sb.toString()
        }

        /** UI 毫秒 → GTP 厘秒字符串（100 → "10"，25 → "2.5"）。 */
        fun formatIntervalCs(intervalMs: Int): String {
            val cs = intervalMs / 10.0
            return if (cs == cs.toLong().toDouble()) cs.toLong().toString() else cs.toString()
        }
    }
}
