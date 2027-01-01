package com.gonpu.engine

import com.gonpu.engine.analyze.AnalyzeSnapshot
import com.gonpu.engine.config.Timeouts
import com.gonpu.engine.gtp.CancelResult
import com.gonpu.engine.gtp.GtpOutcome
import com.gonpu.engine.gtp.StreamEnd
import com.gonpu.engine.log.LogLevel
import com.gonpu.engine.testing.FakeEndpoint
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EngineFacadeTest {

    private val spec = EngineLaunchSpec(
        enginePath = "/data/app/lib/arm64/libkatago.so",
        modelPath = "/files/models/model.bin.gz",
        configPath = "/files/engine/gtp.cfg",
        workDir = "/files/models",
    )

    private val fast = Timeouts(initialLoadMs = 300L, commandMs = 400L, quitMs = 100L, stallMs = 150L)

    private fun buildFacade(
        timeouts: Timeouts = fast,
        maxRestarts: Int = 2,
    ): Pair<EngineFacade, MutableList<FakeEndpoint>> {
        val created = mutableListOf<FakeEndpoint>()
        val facade = EngineFacade(
            factory = EndpointFactory { _ ->
                val ep = FakeEndpoint()
                ep.onCommand = { cmd, e -> if (cmd == "name") e.emit("= KataGo", "") }
                created.add(ep)
                ep
            },
            timeouts = timeouts,
            maxAutoRestarts = maxRestarts,
        )
        return facade to created
    }

    private fun await(timeoutMs: Long = 3_000L, message: String = "condition", cond: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (cond()) return
            Thread.sleep(10L)
        }
        assertTrue("$message not met within $timeoutMs ms", cond())
    }

    // ------------------------------------------------------------ 启动/停止

    @Test
    fun startReachesReadyAfterNameHandshake() {
        val (facade, eps) = buildFacade()
        val states = mutableListOf<EngineState>()
        facade.onState = { states.add(it) }

        assertTrue(facade.start(spec))
        assertTrue(facade.state is EngineState.Ready)
        assertEquals(listOf("name"), eps[0].written.filter { it == "name" })
        assertTrue(states.first() is EngineState.Launching)
        assertTrue(states.any { it is EngineState.Warming })
        assertTrue(states.last() is EngineState.Ready)
        assertTrue((facade.state as EngineState.Ready).loadMs >= 0)
    }

    @Test
    fun spawnFailureIsReported() {
        val facade = EngineFacade(
            factory = EndpointFactory { throw IOException("No such file or directory") },
            timeouts = fast,
        )
        assertFalse(facade.start(spec))
        val st = facade.state as EngineState.Failed
        assertEquals(FailureKind.SPAWN_FAILED, st.kind)
        assertTrue(st.detail.contains("No such file"))
    }

    @Test
    fun initialLoadTimeoutIsReported() {
        val facade = EngineFacade(
            factory = EndpointFactory { FakeEndpoint() }, // 永不回应 name
            timeouts = fast.copy(initialLoadMs = 120L),
        )
        assertFalse(facade.start(spec))
        val st = facade.state as EngineState.Failed
        assertEquals(FailureKind.INITIAL_LOAD_TIMEOUT, st.kind)
    }

    @Test
    fun exitDuringWarmupIsReportedAsExitedEarly() {
        val facade = EngineFacade(
            factory = EndpointFactory {
                FakeEndpoint().apply {
                    onCommand = { cmd, e -> if (cmd == "name") e.crash(139) }
                }
            },
            timeouts = fast,
        )
        assertFalse(facade.start(spec))
        val st = facade.state as EngineState.Failed
        assertEquals(FailureKind.EXITED_EARLY, st.kind)
        assertTrue(st.detail.contains("139"))
    }

    @Test
    fun requestRoundTripsAndStopSetsStopped() {
        val (facade, eps) = buildFacade()
        assertTrue(facade.start(spec))
        val ep = eps[0]

        ep.onCommand = { cmd, e -> if (cmd == "boardsize 19") e.emit("=", "") }
        assertEquals(GtpOutcome.Reply(emptyList<String>()), facade.request("boardsize 19"))

        ep.onCommand = { _, e -> e.emit("? illegal move", "") }
        assertEquals(GtpOutcome.Failure("illegal move"), facade.request("play B Z99"))

        facade.stop()
        assertTrue(facade.state is EngineState.Stopped)
        assertTrue(ep.written.contains("quit"))
        assertFalse(ep.alive)
        // 停止后请求返回 Broken
        assertTrue(facade.request("name") is GtpOutcome.Broken)
    }

    @Test
    fun stderrIsLoggedAndForwarded() {
        val (facade, eps) = buildFacade()
        facade.start(spec)
        var forwarded: String? = null
        facade.onStderr = { forwarded = it }
        eps[0].stderrLine("ERROR: failed to load libSNPE.so")
        assertEquals("ERROR: failed to load libSNPE.so", forwarded)
        assertTrue(facade.logs.any { it.text.contains("libSNPE.so") && it.level == LogLevel.ERROR })
    }

    // ------------------------------------------------------------ 分析 / 搜索

    @Test
    fun analyzeStreamsFramesAndCancelReturnsReady() {
        val (facade, eps) = buildFacade()
        assertTrue(facade.start(spec))
        val ep = eps[0]

        ep.onCommand = { cmd, e ->
            if (cmd.startsWith("kata-analyze")) {
                e.emit("=")
                e.emitLine("info move E4 visits 10 winrate 0.60 scoreLead -1.0 prior 0.35 order 0 pv E4 D4")
                e.emitLine("rootInfo visits 120 winrate 0.55 scoreLead -1.2 utility -0.1")
            }
        }
        val frames = mutableListOf<AnalyzeSnapshot>()
        var ended: StreamEnd? = null
        facade.onAnalyze = { frames.add(it) }
        facade.onAnalyzeEnd = { ended = it }

        assertTrue(facade.startAnalyze('b', intervalMs = 100, maxMoves = 5))
        assertTrue(facade.state is EngineState.Analyzing)
        assertEquals(
            "kata-analyze B 10 rootInfo true ownership true pvVisits true maxmoves 5",
            ep.written.last(),
        )

        assertTrue(frames.isNotEmpty())
        val snap = frames.last()
        assertEquals(120, snap.rootVisits)
        assertEquals(0.55f, snap.rootWinrate!!, 1e-4f)
        assertEquals(-1.2f, snap.rootScoreLead!!, 1e-4f)
        assertEquals("E4", snap.moves[0].move)
        assertEquals(listOf("E4", "D4"), snap.moves[0].pv)

        ep.onBlank = { it.emitBlank() }
        val result = facade.cancelActive(300)
        assertTrue(result is CancelResult.Ended)
        assertEquals(StreamEnd.Completed(null), ended)
        assertTrue(facade.state is EngineState.Ready)
    }

    @Test
    fun searchStreamDeliversPlayCancelledOnCancel() {
        val (facade, eps) = buildFacade()
        assertTrue(facade.start(spec))
        val ep = eps[0]
        ep.onCommand = { cmd, e ->
            if (cmd.startsWith("kata-search_analyze_cancellable")) {
                e.emit("=")
                e.emitLine("rootInfo visits 5 winrate 0.5")
            }
        }
        ep.onBlank = { it.emit("play cancelled"); it.emitBlank() }

        var end: StreamEnd? = null
        assertTrue(facade.startSearch('W', 100, onEnd = { end = it }))
        assertTrue(facade.state is EngineState.Searching)
        assertEquals(
            "kata-search_analyze_cancellable W 10 rootInfo true ownership true pvVisits true maxmoves 5",
            ep.written.last(),
        )

        val result = facade.cancelActive(300)
        assertTrue(result is CancelResult.Ended)
        assertEquals(StreamEnd.Completed("play cancelled"), end)
        assertTrue(facade.state is EngineState.Ready)
    }

    @Test
    fun searchStreamDeliversMoveOnCompletion() {
        val (facade, eps) = buildFacade()
        assertTrue(facade.start(spec))
        val ep = eps[0]
        ep.onCommand = { _, e -> e.emit("=") }
        var end: StreamEnd? = null
        assertTrue(facade.startSearch('B', 100, onEnd = { end = it }))
        ep.emit("info move Q16 visits 5 winrate 0.6", "play Q16", "")
        assertEquals(StreamEnd.Completed("play Q16"), end)
        assertTrue(facade.state is EngineState.Ready)
    }

    // ------------------------------------------------------------ 回调异常兜底

    @Test
    fun analyzeCallbackExceptionDoesNotKillStream() {
        val (facade, eps) = buildFacade()
        assertTrue(facade.start(spec))
        val ep = eps[0]
        ep.onCommand = { cmd, e ->
            if (cmd.startsWith("kata-analyze")) {
                e.emit("=")
                e.emitLine("rootInfo visits 5 winrate 0.5")
            }
        }
        facade.onAnalyze = { throw RuntimeException("ui exploded") }

        assertTrue(facade.startAnalyze('B', 100))
        // 即使 UI 回调抛异常，读线程仍继续消费并正常结束流
        ep.emitLine("info move E4 visits 3 winrate 0.6")
        ep.onBlank = { it.emitBlank() }
        val result = facade.cancelActive(300)
        assertTrue(result is CancelResult.Ended)
        assertTrue(facade.state is EngineState.Ready)
    }

    // ------------------------------------------------------------ 崩溃恢复

    @Test
    fun killForciblyTriggersRecoveryAndUpdatesPid() {
        val (facade, eps) = buildFacade()
        assertTrue(facade.start(spec))
        assertEquals(eps[0].pid, facade.pid)

        facade.killProcessForcibly()
        await(message = "recovered after kill") { eps.size == 2 && facade.state is EngineState.Ready }
        assertFalse(eps[0].alive)
        assertEquals(eps[1].pid, facade.pid)
    }

    @Test
    fun crashTriggersAutoRecoveryToReady() {
        val (facade, eps) = buildFacade()
        assertTrue(facade.start(spec))
        assertEquals(1, eps.size)

        eps[0].crash(139)
        await(message = "recovered to second endpoint") { eps.size == 2 && facade.state is EngineState.Ready }
        assertFalse(eps[0].alive)
        assertTrue(eps[1].written.contains("name"))

        // 新进程可继续服务
        eps[1].onCommand = { cmd, e -> if (cmd == "version") e.emit("= 1.19.0", "") }
        assertEquals(GtpOutcome.Reply(listOf("1.19.0")), facade.request("version"))
    }

    @Test
    fun recoveryStopsAfterMaxAttempts() {
        val (facade, eps) = buildFacade(maxRestarts = 2)
        assertTrue(facade.start(spec))

        eps[0].crash(139)
        await(message = "2nd endpoint") { eps.size == 2 && facade.state is EngineState.Ready }
        eps[1].crash(139)
        await(message = "3rd endpoint") { eps.size == 3 && facade.state is EngineState.Ready }
        eps[2].crash(139)
        await(message = "failed state") { facade.state is EngineState.Failed }

        Thread.sleep(150L)
        assertEquals(3, eps.size)
        assertEquals(FailureKind.CRASHED, (facade.state as EngineState.Failed).kind)
    }

    // ------------------------------------------------------------ 命令构造

    @Test
    fun analyzeCommandUsesCentisecondsAndFlags() {
        assertEquals(
            "kata-analyze B 10 rootInfo true ownership true pvVisits true maxmoves 5",
            EngineFacade.buildAnalyzeCommand("kata-analyze", 'b', 100),
        )
        assertEquals(
            "kata-analyze W 2.5 rootInfo true maxmoves 3",
            EngineFacade.buildAnalyzeCommand(
                "kata-analyze", 'W', 25, maxMoves = 3, ownership = false, pvVisits = false,
            ),
        )
        assertEquals(
            "kata-search_analyze_cancellable B 5 rootInfo true ownership true pvVisits true maxmoves 10",
            EngineFacade.buildAnalyzeCommand("kata-search_analyze_cancellable", 'B', 50, maxMoves = 10),
        )
    }

    @Test
    fun intervalFormattingMatchesEngineCentiseconds() {
        assertEquals("10", EngineFacade.formatIntervalCs(100))
        assertEquals("5", EngineFacade.formatIntervalCs(50))
        assertEquals("20", EngineFacade.formatIntervalCs(200))
        assertEquals("50", EngineFacade.formatIntervalCs(500))
        assertEquals("2.5", EngineFacade.formatIntervalCs(25))
    }

    @Test(expected = IllegalArgumentException::class)
    fun buildAnalyzeRejectsBadColor() {
        EngineFacade.buildAnalyzeCommand("kata-analyze", 'X', 100)
    }

    @Test(expected = IllegalArgumentException::class)
    fun buildAnalyzeRejectsTinyInterval() {
        EngineFacade.buildAnalyzeCommand("kata-analyze", 'B', 5)
    }
}
