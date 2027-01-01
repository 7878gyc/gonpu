package com.gonpu.app

import android.app.Application
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.OpenableColumns
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.gonpu.engine.EngineFacade
import com.gonpu.engine.EngineLaunchSpec
import com.gonpu.engine.EngineState
import com.gonpu.engine.RealEndpointFactory
import com.gonpu.engine.analyze.AnalyzeSnapshot
import com.gonpu.engine.config.ConfigWriter
import com.gonpu.engine.coord.Coord
import com.gonpu.engine.config.EngineSettings
import com.gonpu.engine.config.Timeouts
import com.gonpu.engine.env.ElfArch
import com.gonpu.engine.env.ElfKind
import com.gonpu.engine.env.EnvProbe
import com.gonpu.engine.env.SocMapper
import com.gonpu.engine.failure.FailureClassifier
import com.gonpu.engine.game.GoGame
import com.gonpu.engine.game.PlayResult
import com.gonpu.engine.game.Stone
import com.gonpu.engine.gtp.GtpOutcome
import com.gonpu.engine.gtp.StreamEnd
import com.gonpu.engine.model.ModelValidator
import com.gonpu.engine.model.ValidationResult
import com.gonpu.engine.model.WeightKind
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** M0 调试页的全部 UI 状态（单一 StateFlow，线程安全更新）。 */
data class DebugUiState(
    val state: EngineState = EngineState.Unconfigured,
    val pid: Long = -1L,
    val modelPath: String = "",
    val modelSummary: String = "",
    val socSummary: String = "",
    val forceMaxNn: Boolean = false,
    val humanProfile: String = "",
    val fastTimeouts: Boolean = false,
    val busy: Boolean = false,
    /** Launching/Warming 开始后的已等待秒数。 */
    val elapsedSec: Int = 0,
    val lastGtpResponse: String = "",
    val gtpLog: List<String> = emptyList(),
    val engineLogs: List<String> = emptyList(),
    val analyzeFrames: Int = 0,
    val analyze: AnalyzeSnapshot? = null,
    val lastAnalyzeEnd: String = "",
    val lastTerminal: String = "",
    val lastCrash: String? = null,
    val storageHint: String = "",
    val runtimeStatus: String = "",
    val runtimeBusy: Boolean = false,
    val failureHint: String = "",
    val diagnostics: String? = null,
)

/** 对弈页状态（M1：19 路，人执黑 / AI 执白）。 */
data class GameUiState(
    val cells: List<Int> = List(361) { 0 },
    val lastX: Int = -1,
    val lastY: Int = -1,
    val toMove: Int = 1,
    val capturedByBlack: Int = 0,
    val capturedByWhite: Int = 0,
    val moveCount: Int = 0,
    val humanColor: Int = 1,
    val aiSeconds: Int = 5,
    val aiThinking: Boolean = false,
    val analyzeOn: Boolean = true,
    val showOwnership: Boolean = true,
    val showCandidates: Boolean = true,
    val busy: Boolean = false,
    val status: String = "",
    val result: String? = null,
)

/** 分析主页状态：自由摆子 + 指定行棋方。 */
data class AnalysisUiState(
    val cells: List<Int> = List(361) { 0 },
    val brush: Int = 1,
    val sideToMove: Int = 1,
    val analyzeOn: Boolean = true,
    val showOwnership: Boolean = true,
    val showCandidates: Boolean = true,
    val status: String = "",
)

/**
 * M0 调试页 ViewModel：把 [EngineFacade] 接到 Android 环境（nativeLibraryDir / filesDir /
 * 外部 files 目录），所有阻塞调用都放在 IO 线程，回调统一汇入 [ui]。
 */
class DebugViewModel(app: Application) : AndroidViewModel(app) {

    private val _ui = MutableStateFlow(DebugUiState())
    val ui: StateFlow<DebugUiState> = _ui

    @Volatile
    private var facade: EngineFacade? = null

    @Volatile
    private var facadeFast: Boolean? = null

    private var warmStartAtMs: Long = -1L
    private val gtpLock = Any()
    private val gtpEntries = ArrayDeque<String>()

    // ---- 对弈状态（M1） ----
    private val _game = MutableStateFlow(GameUiState())
    val game: StateFlow<GameUiState> = _game

    /** 所有对局引擎操作串行化（单活动事务的 GTP 会话不支持并发）。 */
    private val gameMutex = Mutex()
    private var goGame = GoGame()
    private var gameStarted = false

    /** 引擎异常/停止后置位；重新 Ready 时重放本地棋局。 */
    @Volatile
    private var needsResync = false
    /** 棋局代次：新局/悔棋/认输时递增，用于丢弃过期的搜索结束回调。 */
    private var gameGeneration = 0

    // ---- 分析主页状态 ----
    private val _analysis = MutableStateFlow(AnalysisUiState())
    val analysis: StateFlow<AnalysisUiState> = _analysis

    private val analysisMutex = Mutex()
    private var analysisCells = IntArray(361)
    private val analysisUndoStack = ArrayDeque<IntArray>()
    @Volatile
    private var analysisDirty = true
    @Volatile
    private var analysisActive = false
    private var analysisSyncJob: Job? = null

    private val htpVersion: Int?

    init {
        val a = getApplication<Application>()
        val defaultModel = File(a.getExternalFilesDir(null) ?: a.filesDir, "models/model.bin.gz").absolutePath
        val soc = detectSoc()
        htpVersion = SocMapper.htpVersionForSoc(soc)
        val hardware = listOfNotNull(soc, Build.HARDWARE?.takeIf { it.isNotBlank() }).joinToString(" / ")
        _ui.value = _ui.value.copy(
            modelPath = defaultModel,
            socSummary = "${hardware.ifBlank { "SoC 未知" }} · " +
                (htpVersion?.let { "HTP v$it" } ?: "HTP 未知"),
        )
        autoDetectModel()
        readLastCrash()
        refreshModelSummary()
        refreshRuntimeStatus()
        startTicker()
    }

    // ------------------------------------------------------------ 表单输入

    fun onModelPathChange(value: String) {
        _ui.update { it.copy(modelPath = value) }
        refreshModelSummary()
    }

    fun onForceMaxNnChange(value: Boolean) = _ui.update { it.copy(forceMaxNn = value) }

    fun onHumanProfileChange(value: String) = _ui.update { it.copy(humanProfile = value) }

    fun onFastTimeoutsChange(value: Boolean) = _ui.update { it.copy(fastTimeouts = value) }

    fun dismissDiagnostics() = _ui.update { it.copy(diagnostics = null) }

    fun onStorageHint(value: String) = _ui.update { it.copy(storageHint = value) }

    // ------------------------------------------------------------ 生命周期动作

    fun start() {
        if (_ui.value.busy) return
        val model = File(_ui.value.modelPath.trim())
        if (!model.isFile) {
            showError("模型文件不存在：${model.absolutePath}")
            return
        }
        warmStartAtMs = SystemClock.elapsedRealtime()
        _ui.update {
            it.copy(
                busy = true, elapsedSec = 0, lastTerminal = "", lastAnalyzeEnd = "",
                analyze = null, analyzeFrames = 0,
            )
        }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                stageFastRpcIfNeeded()
                val f = ensureFacade()
                val spec = buildSpec()
                val ok = f.start(spec)
                appendGtp(if (ok) "启动完成 → Ready" else "启动失败 → ${f.state}")
            } catch (e: Exception) {
                appendGtp("启动异常: ${e.message}")
            }
            _ui.update { it.copy(busy = false) }
            refreshLogs()
        }
    }

    fun stop() {
        val f = facade ?: return
        if (_ui.value.busy) return
        _ui.update { it.copy(busy = true) }
        viewModelScope.launch(Dispatchers.IO) {
            f.stop()
            appendGtp("引擎已停止")
            _ui.update { it.copy(busy = false) }
            refreshLogs()
        }
    }

    /** 调试页「杀进程」：直接强杀引擎（模拟 kill -9），验证崩溃检测与自动恢复。 */
    fun killEngine() {
        val f = facade ?: return
        f.killProcessForcibly()
        appendGtp("kill -9 → 等待自动恢复")
    }

    // ------------------------------------------------------------ GTP 动作

    fun nameVersion() = runSequence(listOf("name", "version"))

    fun newGame() = runSequence(listOf("boardsize 19", "clear_board", "komi 7.5", "kata-set-rules Chinese"))

    fun playD4() = runSequence(listOf("play B D4"))

    fun undo() = runSequence(listOf("undo"))

    fun sendCommand(command: String) {
        val cmd = command.trim()
        if (cmd.isEmpty()) return
        val f = facade
        if (f == null) {
            showError("引擎尚未启动")
            return
        }
        appendGtp("→ $cmd")
        viewModelScope.launch(Dispatchers.IO) {
            val out = f.request(cmd)
            val text = formatOutcome(out)
            _ui.update { it.copy(lastGtpResponse = "$cmd ⇒ $text") }
            appendGtp("← ${text.take(300)}")
        }
    }

    fun startAnalyze() {
        val f = facade ?: run { showError("引擎尚未启动"); return }
        _ui.update { it.copy(analyzeFrames = 0, analyze = null, lastAnalyzeEnd = "") }
        val ok = try {
            f.startAnalyze(color = 'B', intervalMs = 100, maxMoves = 5)
        } catch (e: Exception) {
            showError("开始分析异常：${e.message}")
            false
        }
        if (!ok) showError("开始分析失败（引擎未就绪或已有流在运行）") else appendGtp("→ kata-analyze B 10 …")
    }

    fun searchOneMove() {
        val f = facade ?: run { showError("引擎尚未启动"); return }
        _ui.update { it.copy(analyzeFrames = 0, analyze = null, lastTerminal = "") }
        val ok = try {
            f.startSearch(color = 'W', intervalMs = 100, maxMoves = 5) { end ->
                _ui.update { it.copy(lastTerminal = describeEnd(end)) }
            }
        } catch (e: Exception) {
            showError("开始搜索异常：${e.message}")
            false
        }
        if (!ok) showError("开始搜索失败（引擎未就绪或已有流在运行）") else appendGtp("→ kata-search_analyze_cancellable W 10 …")
    }

    fun cancelStream() {
        val f = facade ?: run { showError("引擎尚未启动"); return }
        viewModelScope.launch(Dispatchers.IO) {
            val r = f.cancelActive(600)
            appendGtp("取消流 ⇒ $r")
        }
    }

    // ------------------------------------------------------------ 对弈（M1）

    /** 进入「对弈」页签：未开局则开新局；已开局则把引擎棋盘重置为本地棋局（分析页可能改过棋盘）。 */
    fun onGameTabEnter() {
        analysisActive = false
        analysisSyncJob?.cancel()
        if (!gameStarted) {
            if (_ui.value.state is EngineState.Ready) newMatch()
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            gameMutex.withLock {
                val f = facade ?: return@withLock
                if (!engineAlive(f.state)) return@withLock
                resyncToEngineLocked(f)
            }
        }
    }

    /** 停留在「对弈」页签期间引擎变成 Ready：还没开过局就自动开新局。 */
    fun onGameEngineReady() {
        if (!gameStarted) newMatch()
    }

    /** 开新局：清空本地棋局 + 重置引擎棋盘 + 启动分析流。 */
    fun newMatch() {
        viewModelScope.launch(Dispatchers.IO) {
            gameMutex.withLock {
                val f = facade
                if (f == null || !engineAlive(f.state)) {
                    _game.update {
                        it.copy(status = "引擎未就绪：请先点上方「启动引擎」；首次使用需先在「调试」页导入模型与运行库")
                    }
                    return@withLock
                }
                _game.update { it.copy(busy = true, result = null, status = "开始新局…", aiThinking = false) }
                try {
                    gameGeneration++
                    stopActiveLocked(f)
                    goGame = GoGame()
                    if (!resetBoardLocked(f)) {
                        _game.update { it.copy(status = "初始化棋盘失败：引擎无响应") }
                        return@withLock
                    }
                    gameStarted = true
                    _ui.update { it.copy(analyzeFrames = 0, analyze = null, lastAnalyzeEnd = "", lastTerminal = "") }
                    publishLocked(status = "新局开始：你执黑先行，点击棋盘落子")
                    startAnalysisLocked(f)
                } finally {
                    _game.update { it.copy(busy = false) }
                }
            }
        }
    }

    /** 玩家点击棋盘 (x, y)。合法性本地先判，再通知引擎。 */
    fun onBoardTap(x: Int, y: Int) {
        val g = _game.value
        if (g.busy) return
        if (g.result != null) {
            _game.update { it.copy(status = "对局已结束，点「重开」开始新局") }
            return
        }
        if (g.aiThinking) {
            _game.update { it.copy(status = "AI 思考中，请稍候（可点「取消思考」）") }
            return
        }
        if (g.toMove != g.humanColor) {
            _game.update { it.copy(status = "现在轮到 AI 落子") }
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            gameMutex.withLock {
                val f = facade ?: return@withLock
                if (!engineAlive(f.state)) {
                    _game.update { it.copy(status = "引擎未就绪") }
                    return@withLock
                }
                val res = goGame.play(x, y)
                if (res is PlayResult.Illegal) {
                    _game.update { it.copy(status = res.reason) }
                    return@withLock
                }
                val mv = (res as PlayResult.Ok).move
                stopActiveLocked(f)
                val vertex = Coord.toGtp(x, y)
                val out = f.request("play ${mv.color.gtp} $vertex")
                if (out !is GtpOutcome.Reply) {
                    goGame.undo()
                    publishLocked(status = "引擎拒绝落子：${formatOutcome(out)}")
                    startAnalysisLocked(f)
                    return@withLock
                }
                appendGtp("→ play ${mv.color.gtp} $vertex")
                publishLocked(status = "${stoneName(mv.color)} $vertex（第 ${goGame.moveCount} 手）")
                if (goGame.sideToMove.code != _game.value.humanColor) {
                    launchAiLocked(f)
                } else {
                    startAnalysisLocked(f)
                }
            }
        }
    }

    /** 停一手（pass）。 */
    fun passMove() {
        val g = _game.value
        if (g.busy || g.aiThinking || g.result != null) return
        if (g.toMove != g.humanColor) {
            _game.update { it.copy(status = "现在轮到 AI，不能替它停一手") }
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            gameMutex.withLock {
                val f = facade ?: return@withLock
                if (!engineAlive(f.state)) {
                    _game.update { it.copy(status = "引擎未就绪") }
                    return@withLock
                }
                stopActiveLocked(f)
                val color = goGame.sideToMove
                val out = f.request("play ${color.gtp} pass")
                if (out !is GtpOutcome.Reply) {
                    publishLocked(status = "引擎拒绝停一手：${formatOutcome(out)}")
                    return@withLock
                }
                goGame.pass()
                publishLocked(status = "${stoneName(color)} 停一手")
                if (goGame.sideToMove.code != _game.value.humanColor) launchAiLocked(f) else startAnalysisLocked(f)
            }
        }
    }

    /** 悔棋：撤到玩家回合（AI 最后一手也一起撤掉）。 */
    fun undoMove() {
        if (_game.value.busy) return
        viewModelScope.launch(Dispatchers.IO) {
            gameMutex.withLock {
                val f = facade ?: return@withLock
                if (!engineAlive(f.state)) {
                    _game.update { it.copy(status = "引擎未就绪") }
                    return@withLock
                }
                if (goGame.moveCount == 0) {
                    _game.update { it.copy(status = "没有可悔的棋") }
                    return@withLock
                }
                gameGeneration++
                stopActiveLocked(f)
                _game.update { it.copy(aiThinking = false, result = null, status = "悔棋…") }
                val steps = (if (goGame.sideToMove.code == _game.value.humanColor) 2 else 1)
                    .coerceAtMost(goGame.moveCount)
                repeat(steps) {
                    val out = f.request("undo")
                    if (out is GtpOutcome.Reply) goGame.undo()
                }
                publishLocked(status = "已悔棋（第 ${goGame.moveCount} 手）", result = null)
                if (goGame.sideToMove.code != _game.value.humanColor) {
                    launchAiLocked(f)
                } else {
                    startAnalysisLocked(f)
                }
            }
        }
    }

    /** 认输。 */
    fun resign() {
        if (_game.value.result != null) return
        viewModelScope.launch(Dispatchers.IO) {
            gameMutex.withLock {
                val f = facade
                gameGeneration++
                if (f != null) stopActiveLocked(f)
                _game.update { it.copy(aiThinking = false) }
                publishLocked(status = "你已认输", result = "你已认输，白棋胜")
            }
        }
    }

    /** 手动触发 / 恢复 AI 落子（取消思考后或轮到 AI 却停着时用）。 */
    fun aiMoveNow() {
        if (_game.value.aiThinking || _game.value.result != null) return
        viewModelScope.launch(Dispatchers.IO) {
            gameMutex.withLock {
                val f = facade ?: return@withLock
                if (!engineAlive(f.state)) {
                    _game.update { it.copy(status = "引擎未就绪") }
                    return@withLock
                }
                if (goGame.sideToMove.code == _game.value.humanColor) {
                    _game.update { it.copy(status = "现在轮到你落子") }
                    return@withLock
                }
                stopActiveLocked(f)
                launchAiLocked(f)
            }
        }
    }

    /** 取消当前 AI 思考。 */
    fun cancelAi() {
        val f = facade ?: return
        viewModelScope.launch(Dispatchers.IO) {
            if (f.state is EngineState.Searching) {
                val r = f.cancelActive(900)
                appendGtp("取消 AI 思考 ⇒ $r")
            }
        }
    }

    fun toggleAnalyze() {
        _game.update { it.copy(analyzeOn = !it.analyzeOn) }
        val on = _game.value.analyzeOn
        viewModelScope.launch(Dispatchers.IO) {
            gameMutex.withLock {
                val f = facade ?: return@withLock
                if (!engineAlive(f.state)) return@withLock
                if (on) {
                    startAnalysisLocked(f)
                } else if (f.state is EngineState.Analyzing) {
                    f.cancelActive(800)
                }
            }
        }
    }

    fun toggleOwnership() = _game.update { it.copy(showOwnership = !it.showOwnership) }

    fun toggleCandidates() = _game.update { it.copy(showCandidates = !it.showCandidates) }

    fun setAiSeconds(sec: Int) = _game.update { it.copy(aiSeconds = sec.coerceIn(1, 60)) }

    // ---- 对弈内部工具 ----

    private fun engineAlive(st: EngineState): Boolean =
        st is EngineState.Ready || st is EngineState.Analyzing || st is EngineState.Searching

    private fun stopActiveLocked(f: EngineFacade) {
        if (f.state is EngineState.Analyzing || f.state is EngineState.Searching) {
            f.cancelActive(1000)
        }
    }

    private fun resetBoardLocked(f: EngineFacade): Boolean {
        for (cmd in listOf("boardsize 19", "clear_board", "komi 7.5", "kata-set-rules Chinese")) {
            if (f.request(cmd) !is GtpOutcome.Reply) return false
        }
        return true
    }

    private fun publishLocked(
        status: String? = null,
        result: String? = _game.value.result,
        aiThinking: Boolean = _game.value.aiThinking,
    ) {
        val snap = goGame.snapshot()
        _game.update {
            it.copy(
                cells = snap.cells,
                lastX = snap.lastX,
                lastY = snap.lastY,
                toMove = snap.toMove.code,
                capturedByBlack = snap.blackCaptured,
                capturedByWhite = snap.whiteCaptured,
                moveCount = snap.moveCount,
                status = status ?: it.status,
                result = result,
                aiThinking = aiThinking,
            )
        }
    }

    private fun startAnalysisLocked(f: EngineFacade) {
        val g = _game.value
        if (!g.analyzeOn || g.result != null) return
        if (f.state !is EngineState.Ready) return
        val color = goGame.sideToMove.gtp
        if (f.startAnalyze(color, intervalMs = 100, maxMoves = 5)) {
            appendGtp("→ kata-analyze $color 10 …")
        }
    }

    /** 调用方需持有 [gameMutex]。 */
    private fun launchAiLocked(f: EngineFacade) {
        val aiColor = goGame.sideToMove
        val sec = _game.value.aiSeconds.coerceIn(1, 60)
        // 每步思考上限：用 absolute 重置该方时钟（否则引擎用默认 1s+5×5s 的回落时限）
        f.request("kata-time_settings absolute $sec")
        _ui.update { it.copy(analyzeFrames = 0, analyze = null, lastAnalyzeEnd = "") }
        val gen = gameGeneration
        val ok = try {
            f.startSearch(aiColor.gtp, intervalMs = 100, maxMoves = 5) { end ->
                viewModelScope.launch(Dispatchers.IO) { handleSearchEnd(end, gen) }
            }
        } catch (_: Exception) {
            false
        }
        if (!ok) {
            publishLocked(status = "AI 搜索启动失败（引擎未就绪）")
        } else {
            appendGtp("→ kata-search_analyze_cancellable ${aiColor.gtp} 10 …")
            publishLocked(status = "${stoneName(aiColor)} 思考中…（每步上限 ${sec}s）", aiThinking = true)
        }
    }

    private suspend fun handleSearchEnd(end: StreamEnd, gen: Int) {
        gameMutex.withLock {
            if (gen != gameGeneration) return@withLock // 新局/悔棋/认输后的过期回调
            _game.update { it.copy(aiThinking = false) }
            when (end) {
                is StreamEnd.Completed -> {
                    val line = end.terminalLine?.trim()
                    _ui.update { it.copy(lastTerminal = "Completed(${line ?: "无终局行"})") }
                    when {
                        line == null -> publishLocked(status = "搜索结束但没有落子结果")
                        line.contains("cancelled", true) ->
                            publishLocked(status = "已取消 AI 思考；轮到${stoneName(goGame.sideToMove)}，可点「AI 走一手」继续")
                        line.startsWith("play ") -> {
                            val vertex = line.removePrefix("play ").trim()
                            val aiColor = goGame.sideToMove
                            val f = facade
                            when {
                                vertex.equals("resign", true) -> {
                                    val winner = if (aiColor == Stone.BLACK) "白" else "黑"
                                    publishLocked(
                                        status = "${stoneName(aiColor)} 认输",
                                        result = "${stoneName(aiColor)}认输，${winner}棋胜",
                                    )
                                }
                                vertex.equals("pass", true) -> {
                                    f?.request("play ${aiColor.gtp} pass")
                                    goGame.pass()
                                    publishLocked(status = "${stoneName(aiColor)} 停一手")
                                    afterAiMoveLocked(f)
                                }
                                else -> {
                                    val p = Coord.fromGtp(vertex)
                                    if (p == null) {
                                        publishLocked(status = "无法解析 AI 落子: $line")
                                        return@withLock
                                    }
                                    if (!applyVertexLocked(aiColor, vertex)) return@withLock
                                    publishLocked(status = "${stoneName(aiColor)} 落子 $vertex（第 ${goGame.moveCount} 手）")
                                    afterAiMoveLocked(f)
                                }
                            }
                        }
                        else -> publishLocked(status = "搜索返回: $line")
                    }
                }
                is StreamEnd.Failed -> publishLocked(status = "搜索被拒: ${end.message}")
                is StreamEnd.Broken -> publishLocked(status = "搜索中断（引擎异常，等待自动恢复）")
            }
        }
    }

    private fun applyVertexLocked(color: Stone, vertex: String): Boolean {
        val p = Coord.fromGtp(vertex)
        if (p == null) {
            _game.update { it.copy(status = "非法坐标: $vertex") }
            return false
        }
        val res = goGame.play(p.first, p.second)
        if (res is PlayResult.Illegal) {
            _game.update { it.copy(status = "AI 落子与本地规则冲突: ${res.reason}") }
            return false
        }
        facade?.request("play ${color.gtp} $vertex")
        appendGtp("→ play ${color.gtp} $vertex")
        return true
    }

    private fun afterAiMoveLocked(f: EngineFacade?) {
        if (f == null || _game.value.result != null) return
        if (goGame.sideToMove.code == _game.value.humanColor) {
            startAnalysisLocked(f)
        } else {
            launchAiLocked(f)
        }
    }

    /** 重置引擎棋盘并按本地棋局重放，之后恢复分析流或 AI 回合（调用方需持有 gameMutex）。 */
    private suspend fun resyncToEngineLocked(f: EngineFacade) {
        gameGeneration++
        stopActiveLocked(f)
        _game.update { it.copy(aiThinking = false, status = "正在同步棋局…") }
        if (!resetBoardLocked(f)) {
            _game.update { it.copy(status = "棋盘同步失败：引擎无响应") }
            return
        }
        for (m in goGame.moves) {
            f.request("play ${m.color.gtp} ${m.vertex}")
        }
        publishLocked(status = "已同步棋局（第 ${goGame.moveCount} 手）", result = _game.value.result)
        if (_game.value.result == null) {
            if (goGame.sideToMove.code != _game.value.humanColor) {
                launchAiLocked(f)
            } else {
                startAnalysisLocked(f)
            }
        }
    }

    /** 引擎崩溃自动恢复后：重放本地棋局到新进程，再恢复分析 / AI 回合。 */
    private suspend fun resyncAfterRecovery() {
        gameMutex.withLock {
            val f = facade ?: return@withLock
            if (f.state !is EngineState.Ready || !gameStarted) return@withLock
            resyncToEngineLocked(f)
        }
    }

    // ------------------------------------------------------------ 分析主页（自由摆子）

    /** 进入「分析」页签：总是重新同步（从对弈切回来时引擎棋盘已被对弈占用）。 */
    fun onAnalysisTabEnter() {
        analysisActive = true
        analysisDirty = true
        triggerAnalysisSync()
    }

    /** 进入「调试」页签：暂停分析/对弈流，避免与手工 GTP 命令抢事务。 */
    fun onDebugTabEnter() {
        analysisActive = false
        analysisSyncJob?.cancel()
        viewModelScope.launch(Dispatchers.IO) {
            gameMutex.withLock {
                val f = facade ?: return@withLock
                if (f.state is EngineState.Analyzing || f.state is EngineState.Searching) {
                    stopActiveLocked(f)
                }
            }
        }
    }

    /** 停留在「分析」页签期间引擎变成 Ready：有未同步的改动才同步。 */
    fun onAnalysisEngineReady() {
        if (analysisActive && analysisDirty) triggerAnalysisSync()
    }

    private fun triggerAnalysisSync() {
        analysisSyncJob?.cancel()
        analysisSyncJob = viewModelScope.launch(Dispatchers.IO) {
            delay(120) // 合并连续点按
            if (!analysisActive) return@launch
            analysisMutex.withLock {
                if (!analysisActive) return@withLock
                val f = facade ?: return@withLock
                if (!engineAlive(f.state)) {
                    _analysis.update { it.copy(status = "引擎未就绪：请先点「启动引擎」") }
                    return@withLock
                }
                syncAnalysisLocked(f)
            }
        }
    }

    /** 点击分析棋盘：空点按当前刷子摆子，已有子则删除。 */
    fun onAnalysisTap(x: Int, y: Int) {
        if (x !in 0 until 19 || y !in 0 until 19) return
        val idx = y * 19 + x
        analysisUndoStack.addLast(analysisCells.copyOf())
        while (analysisUndoStack.size > 80) analysisUndoStack.removeFirst()
        val cur = analysisCells[idx]
        val brush = _analysis.value.brush
        analysisCells[idx] = if (cur != 0) 0 else brush
        val vertex = Coord.toGtp(x, y)
        publishAnalysis(
            status = if (cur != 0) "已删除 $vertex" else "已摆${if (brush == 1) "黑" else "白"} $vertex",
        )
        analysisDirty = true
        triggerAnalysisSync()
    }

    private fun publishAnalysis(status: String? = null) {
        _analysis.update { it.copy(cells = analysisCells.toList(), status = status ?: it.status) }
    }

    fun analysisSetBrush(code: Int) {
        _analysis.update { it.copy(brush = if (code == 2) 2 else 1) }
    }

    fun analysisSetSide(code: Int) {
        val side = if (code == 2) 2 else 1
        if (_analysis.value.sideToMove == side) return
        _analysis.update { it.copy(sideToMove = side) }
        analysisDirty = true
        triggerAnalysisSync()
    }

    fun analysisUndo() {
        val prev = analysisUndoStack.removeLastOrNull()
        if (prev == null) {
            _analysis.update { it.copy(status = "没有可撤销的步骤") }
            return
        }
        analysisCells = prev
        publishAnalysis(status = "已撤销上一步")
        analysisDirty = true
        triggerAnalysisSync()
    }

    fun analysisClear() {
        if (_analysis.value.cells.all { it == 0 }) {
            _analysis.update { it.copy(status = "棋盘已经是空的") }
            return
        }
        analysisUndoStack.addLast(analysisCells.copyOf())
        analysisCells = IntArray(361)
        publishAnalysis(status = "已清空棋盘")
        analysisDirty = true
        triggerAnalysisSync()
    }

    fun analysisToggleAnalyze() {
        _analysis.update { it.copy(analyzeOn = !it.analyzeOn) }
        analysisDirty = true
        triggerAnalysisSync()
    }

    fun analysisToggleOwnership() = _analysis.update { it.copy(showOwnership = !it.showOwnership) }

    fun analysisToggleCandidates() = _analysis.update { it.copy(showCandidates = !it.showCandidates) }

    /** 把当前摆子局面下发给引擎（set_position / clear_board）并重新开始分析。 */
    private suspend fun syncAnalysisLocked(f: EngineFacade) {
        stopActiveLocked(f)
        val a = _analysis.value
        for (cmd in listOf("boardsize 19", "komi 7.5", "kata-set-rules Chinese")) {
            if (f.request(cmd) !is GtpOutcome.Reply) {
                _analysis.update { it.copy(status = "引擎无响应（$cmd）") }
                return
            }
        }
        val pairs = buildString {
            for (i in 0 until 361) {
                val v = analysisCells[i]
                if (v == 0) continue
                if (isNotEmpty()) append(' ')
                append(if (v == 1) "B " else "W ")
                append(Coord.toGtp(i % 19, i / 19))
            }
        }
        val setup = if (pairs.isEmpty()) "clear_board" else "set_position $pairs"
        val out = f.request(setup)
        if (out !is GtpOutcome.Reply) {
            val msg = (out as? GtpOutcome.Failure)?.message ?: "引擎无响应"
            _analysis.update { it.copy(status = "该局面被引擎拒绝（是否有无气棋子？）：$msg") }
            return
        }
        _ui.update { it.copy(analyzeFrames = 0, analyze = null, lastAnalyzeEnd = "", lastTerminal = "") }
        analysisDirty = false
        if (!a.analyzeOn) {
            _analysis.update { it.copy(status = "分析已关闭（打开「分析」开关即重新计算）") }
            return
        }
        val color = if (a.sideToMove == 1) 'B' else 'W'
        if (f.startAnalyze(color, intervalMs = 100, maxMoves = 5)) {
            appendGtp("→ $setup")
            val stones = analysisCells.count { it != 0 }
            _analysis.update {
                it.copy(status = "分析中：轮${if (color == 'B') "黑" else "白"} · ${stones} 子局面")
            }
        } else {
            _analysis.update { it.copy(status = "分析启动失败（引擎未就绪或已有任务在跑）") }
        }
    }

    private fun stoneName(s: Stone): String = when (s) {
        Stone.BLACK -> "黑"
        Stone.WHITE -> "白"
        else -> "空"
    }

    // ------------------------------------------------------------ 模型导入与崩溃记录

    /**
     * SAF 导入模型：可一次多选（.bin.gz + 同名 .dlc/.tflite），复制到私有 filesDir/models/。
     * 无需任何存储权限；导入后自动把模型路径指向所选的 .bin.gz。
     */
    fun importModel(uris: List<Uri>) {
        if (uris.isEmpty()) return
        val a = getApplication<Application>()
        val dir = File(a.filesDir, "models").apply { mkdirs() }
        viewModelScope.launch(Dispatchers.IO) {
            var binGz: File? = null
            val copied = mutableListOf<String>()
            for (uri in uris) {
                val name = queryDisplayName(a, uri) ?: "import-${System.currentTimeMillis()}.bin"
                val target = File(dir, name)
                try {
                    val input = a.contentResolver.openInputStream(uri)
                    if (input == null) {
                        appendGtp("无法打开：$name")
                        continue
                    }
                    input.use { ins -> target.outputStream().use { outs -> ins.copyTo(outs) } }
                    copied.add("${name}(${formatBytes(target.length())})")
                    if (name.endsWith(".bin.gz")) binGz = target
                } catch (e: Exception) {
                    appendGtp("导入失败 $name: ${e.message}")
                }
            }
            appendGtp("导入完成(${copied.size} 个文件): ${copied.joinToString()}")
            val picked = binGz
            if (picked != null) {
                _ui.update { it.copy(modelPath = picked.absolutePath, storageHint = "已导入 ${copied.size} 个文件到 ${dir.absolutePath}") }
                refreshModelSummary()
            } else {
                _ui.update { it.copy(storageHint = "已复制 ${copied.size} 个文件，但没选到 .bin.gz 存根：请连同名存根与加速文件一起选择") }
            }
        }
    }

    private fun queryDisplayName(a: Application, uri: Uri): String? = runCatching {
        a.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull()

    /** 启动时在已知的两个模型目录里自动发现 *.bin.gz，免去手动填路径。 */
    private fun autoDetectModel() {
        val a = getApplication<Application>()
        val dirs = listOfNotNull(
            a.getExternalFilesDir(null)?.let { File(it, "models") },
            File(a.filesDir, "models"),
        )
        val found = dirs.asSequence()
            .flatMap { d -> d.listFiles { f -> f.isFile && f.name.endsWith(".bin.gz") }?.asSequence() ?: emptySequence() }
            .firstOrNull()
        if (found != null) {
            _ui.update { it.copy(modelPath = found.absolutePath) }
        }
    }

    private fun readLastCrash() {
        val text = GoNpuApp.lastCrash(getApplication<Application>().filesDir)
        if (!text.isNullOrBlank()) {
            _ui.update { it.copy(lastCrash = text) }
        }
    }

    fun clearLastCrash() {
        val a = getApplication<Application>()
        File(File(a.filesDir, "logs"), GoNpuApp.LAST_CRASH_FILE).delete()
        _ui.update { it.copy(lastCrash = null) }
    }

    // ------------------------------------------------------------ 内部实现

    private fun ensureFacade(): EngineFacade {
        val fast = _ui.value.fastTimeouts
        val existing = facade
        if (existing != null && facadeFast == fast) return existing
        existing?.shutdown()

        val timeouts = if (fast) {
            Timeouts(initialLoadMs = 15_000L, commandMs = 3_000L, quitMs = 800L, stallMs = 2_000L)
        } else {
            Timeouts()
        }
        val f = EngineFacade(RealEndpointFactory(), timeouts)
        f.onState = { st ->
            if (st is EngineState.Launching && st.attempt > 1) {
                warmStartAtMs = SystemClock.elapsedRealtime()
            }
            if (st is EngineState.Failed || st is EngineState.Stopped) {
                needsResync = true
            }
            var hint = ""
            if (st is EngineState.Failed) {
                appendGtp("状态 → Failed(${st.kind}: ${st.detail})")
                val tail = f.logs.takeLast(80).map { it.text }
                hint = FailureClassifier.classify(tail).hint
                if (hint.contains("运行库")) {
                    hint += "（本机检测：${missingRuntimeSummary()}）"
                }
            }
            _ui.update { it.copy(state = st, pid = f.pid, failureHint = hint) }
            refreshLogs()
            if (st is EngineState.Ready && needsResync) {
                needsResync = false
                viewModelScope.launch(Dispatchers.IO) { resyncAfterRecovery() }
            }
        }
        f.onStderr = { refreshLogs() }
        f.onAnalyze = { snap ->
            _ui.update { it.copy(analyze = snap, analyzeFrames = it.analyzeFrames + 1) }
        }
        f.onAnalyzeEnd = { end ->
            _ui.update { it.copy(lastAnalyzeEnd = describeEnd(end)) }
            refreshLogs()
        }
        facade = f
        facadeFast = fast
        return f
    }

    /**
     * 引擎确保 ADSP_LIBRARY_PATH 的候选顺序（snpebackend.cpp ensureAdspLibraryPath）：
     *   1) <模型目录>/hexagon   2) <模型目录的上级>/hexagon   3) libSNPE.so 所在目录/hexagon
     * 其中 3) 依赖 dlsym(RTLD_DEFAULT) 找 libSNPE 符号，但 libSNPE 是 RTLD_LOCAL dlopen 的，
     * 这条不生效；所以 App 必须把 skel 放到模型目录下的 hexagon/（候选 1）。
     * 这里在启动前把 runtimes/hexagon 的内容同步一份到模型目录/hexagon。
     */
    private fun stageHexagonForModel(modelDir: File) {
        val src = File(runtimesDir(), "hexagon")
        val files = src.listFiles()?.filter { it.isFile } ?: return
        if (files.isEmpty()) return
        try {
            val dst = File(modelDir, "hexagon").apply { mkdirs() }
            val names = files.map { it.name }.toSet()
            // 清掉旧版本遗留、当前 runtimes/hexagon 里已不存在的文件（例如以前导入过的 QNN skel）
            dst.listFiles()?.forEach { old ->
                if (old.isFile && old.name !in names) old.delete()
            }
            for (f in files) {
                val target = File(dst, f.name)
                if (!target.isFile || target.length() != f.length()) {
                    f.copyTo(target, overwrite = true)
                }
            }
        } catch (_: Exception) {
        }
    }

    private fun syncHexagonToModels(rt: File, a: Application) {
        // 把所有候选模型目录下的 hexagon 都同步一份（默认 filesDir/models、外部私有 models）
        val dirs = listOfNotNull(
            File(a.filesDir, "models"),
            a.getExternalFilesDir(null)?.let { File(it, "models") },
        )
        for (d in dirs) stageHexagonForModel(d)
    }

    /** 读文件头判断是宿主 AArch64 库还是 Hexagon DSP 库（读不到返回 NOT_ELF）。 */
    private fun classifyRuntimeFile(a: Application, uri: Uri, name: String): ElfKind {
        if (name.lowercase().endsWith(".cat")) return ElfKind.NOT_ELF
        return try {
            a.contentResolver.openInputStream(uri)?.use { ins ->
                val buf = ByteArray(20)
                var got = 0
                while (got < buf.size) {
                    val n = ins.read(buf, got, buf.size - got)
                    if (n < 0) break
                    got += n
                }
                ElfArch.classify(if (got == buf.size) buf else buf.copyOf(got))
            } ?: ElfKind.NOT_ELF
        } catch (_: Exception) {
            ElfKind.NOT_ELF
        }
    }

    private fun isDspFile(f: File): Boolean {
        if (!f.isFile) return false
        if (f.name.lowercase().endsWith(".cat")) return true
        return try {
            val buf = ByteArray(20)
            f.inputStream().use { ins ->
                var got = 0
                while (got < buf.size) {
                    val n = ins.read(buf, got, buf.size - got)
                    if (n < 0) break
                    got += n
                }
                if (got < 20) return false
            }
            ElfArch.classify(buf) == ElfKind.HEXAGON_DSP
        } catch (_: Exception) {
            false
        }
    }

    private fun isHostAarch64(f: File): Boolean {
        if (!f.isFile) return false
        return try {
            val buf = ByteArray(20)
            f.inputStream().use { ins ->
                var got = 0
                while (got < buf.size) {
                    val n = ins.read(buf, got, buf.size - got)
                    if (n < 0) break
                    got += n
                }
                if (got < 20) return false
            }
            ElfArch.classify(buf) == ElfKind.AARCH64
        } catch (_: Exception) {
            false
        }
    }

    /**
     * 把放错目录的运行库归位：
     *   runtimes/ 里的 DSP ELF / .cat  -> runtimes/hexagon/
     *   runtimes/hexagon/ 里的 AArch64 ELF -> runtimes/
     * 这样无论用户按什么顺序、怎么多选导入，目录结构都与 runtime.7z 解压后的
     * lib/arm64-v8a + hexagon/vNN 一致。
     */
    private fun normalizeRuntimeLayout() {
        val rt = runtimesDir()
        val hex = File(rt, "hexagon").apply { mkdirs() }
        try {
            rt.listFiles()?.forEach { f ->
                if (isDspFile(f)) {
                    val target = File(hex, f.name)
                    if (target.exists()) target.delete()
                    if (!f.renameTo(target)) {
                        f.copyTo(target, overwrite = true)
                        f.delete()
                    }
                }
            }
            hex.listFiles()?.forEach { f ->
                if (isHostAarch64(f)) {
                    val target = File(rt, f.name)
                    target.delete()
                    if (!f.renameTo(target)) {
                        f.copyTo(target, overwrite = true)
                        f.delete()
                    }
                }
            }
        } catch (_: Exception) {
        }
    }

    private fun buildSpec(): EngineLaunchSpec {
        val app = getApplication<Application>()
        val ui = _ui.value
        val model = File(ui.modelPath.trim()).absoluteFile
        val modelDir = model.parentFile ?: app.filesDir
        val cfg = File(app.filesDir, "engine/gtp.cfg")
        val logDir = File(app.filesDir, "logs/engine")
        logDir.mkdirs()
        normalizeRuntimeLayout()
        stageHexagonForModel(modelDir)

        ConfigWriter.write(
            EngineSettings(
                logDir = logDir.absolutePath,
                forceMaxNNSize = ui.forceMaxNn,
                humanProfile = ui.humanProfile.trim().ifEmpty { null },
            ),
            cfg,
        )

        val nativeLib = app.applicationInfo.nativeLibraryDir
        val runtimes = File(app.filesDir, "runtimes")
        val libDir = File(app.filesDir, "lib")

        // 引擎 snpeapi.cpp：先 dlopen 裸名，再按 LD_LIBRARY_PATH 各段拼绝对路径 dlopen；
        // litertbackend.cpp 也会读 LD_LIBRARY_PATH。runtimes 放最前（我们的 libSNPE.so 等），
        // 后面跟 vendor/system 目录，保证依赖库（libc++ 等）可被 linker 找到。
        val ldLibraryPath = listOf(
            runtimes.absolutePath,
            File(runtimes, "hexagon").absolutePath,
            libDir.absolutePath,
            "/vendor/lib64",
            "/system/vendor/lib64",
            "/system/lib64",
        ).joinToString(":")

        // 引擎会按 cwd/模型目录推导 hexagon 并覆盖本变量；这里给的是兜底顺序
        val adsp = listOf(
            File(modelDir, "hexagon").absolutePath,
            File(runtimes, "hexagon").absolutePath,
            runtimes.absolutePath,
            nativeLib,
            File(app.filesDir, "app/hexagon").absolutePath,
            "/system/lib/rfsa/adsp",
            "/system/vendor/lib/rfsa/adsp",
            "/dsp",
        ).joinToString(";")

        val env = mutableMapOf(
            "ADSP_LIBRARY_PATH" to adsp,
            "LD_LIBRARY_PATH" to ldLibraryPath,
        )
        // 明确告诉引擎 hexagon 目录（仅当已放好文件时），避免依赖“继承 ADSP_LIBRARY_PATH 第一段”的兜底
        val hexDir = File(modelDir, "hexagon")
        if (hexDir.isDirectory && hexDir.listFiles()?.isNotEmpty() == true) {
            env["KATAGO_HEXAGON_DIR"] = hexDir.absolutePath
        }

        return EngineLaunchSpec(
            enginePath = File(nativeLib, "libkatago.so").absolutePath,
            modelPath = model.absolutePath,
            configPath = cfg.absolutePath,
            workDir = modelDir.absolutePath,
            env = env,
        )
    }

    // ------------------------------------------------------------ 运行库（runtime.7z）

    private fun runtimesDir(): File = File(getApplication<Application>().filesDir, "runtimes")

    /** 本机运行库就绪检查（只查我们关心的文件）。 */
    private fun missingRuntimeFiles(): List<String> {
        val app = getApplication<Application>()
        val rt = runtimesDir()
        val htp = htpVersion ?: 73
        val required = listOf(
            File(rt, "libSNPE.so"),
            File(rt, "libSnpeHtpV${htp}Stub.so"),
            File(rt, "libSnpeHtpPrepare.so"),
            File(rt, "libQnnSystem.so"),
            File(rt, "hexagon/libSnpeHtpV${htp}Skel.so"),
            File(rt, "hexagon/libsnpehtpv${htp}.cat"),
            File(app.filesDir, "lib/libcdsprpc.so"),
        )
        return required.filter { !it.isFile }.map { it.parentFile?.name?.let { p -> if (p == "runtimes") it.name else "$p/${it.name}" } ?: it.name }
    }

    private fun missingRuntimeSummary(): String {
        val missing = missingRuntimeFiles()
        return if (missing.isEmpty()) "运行库文件齐全" else "缺 ${missing.joinToString()}"
    }

    /**
     * 引擎的 snpeEnsureFastrpcLoaded() 会从 /data/data/<pkg>/files/lib/libcdsprpc.so 预加载
     * FastRPC 客户端（vendor 里的绝对路径对 app namespace 不可见，数据目录里的副本可以）。
     * 设备 /vendor/lib64/libcdsprpc.so 可读时自动复制一份；已有则跳过。
     */
    private fun stageFastRpcIfNeeded() {
        val app = getApplication<Application>()
        val dest = File(app.filesDir, "lib/libcdsprpc.so")
        if (dest.isFile && dest.length() > 100_000L) return
        val src = listOf(
            "/vendor/lib64/libcdsprpc.so",
            "/system/vendor/lib64/libcdsprpc.so",
            "/vendor/lib/libcdsprpc.so",
        ).map { File(it) }.firstOrNull { it.isFile && it.canRead() } ?: return
        try {
            dest.parentFile?.mkdirs()
            src.inputStream().use { i -> dest.outputStream().use { o -> i.copyTo(o) } }
        } catch (_: Exception) {
        }
    }

    private fun runtimeCounts(): Pair<Int, Int> {
        val rt = runtimesDir()
        val host = rt.listFiles()?.count { it.isFile } ?: 0
        val hex = File(rt, "hexagon").listFiles()?.count { it.isFile } ?: 0
        return host to hex
    }

    private fun refreshRuntimeStatus() {
        val missing = missingRuntimeFiles()
        val (host, hex) = runtimeCounts()
        val htp = htpVersion ?: "?"
        val text = when {
            missing.isNotEmpty() ->
                "运行库: 未就绪（缺 ${missing.joinToString()}）— 解压 runtime.7z 后点「导入运行库」，分别选中 lib/arm64-v8a 与 hexagon/v$htp 的全部文件"
            host < 40 || hex < 12 ->
                "运行库: 核心就绪（host $host / hexagon $hex）— 建议把 lib/arm64-v8a 与 hexagon/v$htp 的**全部**文件都导入，避免与系统预装的 QNN 库版本混用"
            else ->
                "运行库: 就绪（host $host / hexagon $hex · HTP v$htp）"
        }
        _ui.update { it.copy(runtimeStatus = text) }
    }

    /**
     * 导入运行库文件（SAF 多选，可一次选多个 .so / .cat）：
     * 把 PC 上解压出的 runtime.7z 里的文件选进来，按 **ELF 架构**自动归位：
     *   - ELF64 / AArch64  -> runtimes/            宿主库（libSNPE.so、libSnpeHtpPrepare.so、libQnnSystem.so、libQnnHtp*.so …）
     *   - ELF32 / QDSP6 或 .cat -> runtimes/hexagon/  DSP 库（libSnpeHtpV73Skel.so、libQnnHtpV73Skel.so、libsnpehtpv73.cat …）
     * 再同步一份到各模型目录下的 hexagon/（引擎 ADSP_LIBRARY_PATH 的首选位置）。
     *
     * 同名文件（如 libQnnSystem.so 在 lib/ 和 hexagon/ 各有一份，架构不同）也能区分开。
     *
     * 说明：runtime.7z 用了 7z 的 ARM64 BCJ 过滤器（0x0A），commons-compress 等纯 Java 解码器
     * 不支持，所以 M0 调试页不做应用内 7z 解压；在 PC 解压后导入即可。
     */
    fun importRuntime(uris: List<Uri>) {
        if (uris.isEmpty()) return
        val a = getApplication<Application>()
        val rt = runtimesDir()
        val hex = File(rt, "hexagon")
        val libDir = File(a.filesDir, "lib")
        val skip = listOf(
            "libkatago", "libpython", "libsdl2", "libopencv", "libmain.so",
            "libimgtosgf", "libleelaz",
        )
        viewModelScope.launch(Dispatchers.IO) {
            val placedHost = mutableListOf<String>()
            val placedHex = mutableListOf<String>()
            for (uri in uris) {
                val name = queryDisplayName(a, uri) ?: continue
                val lower = name.lowercase()
                if (skip.any { lower.startsWith(it) }) continue
                val kind = classifyRuntimeFile(a, uri, name)
                val isDsp = kind == ElfKind.HEXAGON_DSP || lower.endsWith(".cat")
                val dest = when {
                    lower.startsWith("libcdsprpc") && !isDsp -> File(libDir, name)
                    isDsp -> File(hex, name)
                    else -> File(rt, name)
                }
                try {
                    dest.parentFile?.mkdirs()
                    val input = a.contentResolver.openInputStream(uri) ?: continue
                    input.use { i -> dest.outputStream().use { o -> i.copyTo(o) } }
                    if (isDsp) placedHex.add(name) else placedHost.add(name)
                } catch (e: Exception) {
                    appendGtp("运行库导入失败 $name: ${e.message}")
                }
            }
            normalizeRuntimeLayout()
            syncHexagonToModels(rt, a)
            stageFastRpcIfNeeded()
            appendGtp("运行库导入: 宿主 ${placedHost.size} 个 [${placedHost.joinToString()}], hexagon ${placedHex.size} 个 [${placedHex.joinToString()}]")
            refreshRuntimeStatus()
            appendGtp("运行库状态: ${_ui.value.runtimeStatus}")
        }
    }

    /**
     * 通过 SAF 目录授权（OpenDocumentTree）一次性递归导入整个 runtime 文件夹：
     * 用户只需选一次文件夹（例如解压出的 `runtime/`，或包含它的 Download 目录），
     * 免去手动全选几十个文件。按 ELF 架构自动归位（AArch64 → runtimes/；
     * QDSP6 / .cat → runtimes/hexagon/），已存在且大小相同的文件直接跳过。
     */
    fun importRuntimeTree(treeUri: Uri) {
        val a = getApplication<Application>()
        try {
            a.contentResolver.takePersistableUriPermission(
                treeUri,
                android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION,
            )
        } catch (_: Exception) {
        }
        viewModelScope.launch(Dispatchers.IO) {
            val root = runCatching { DocumentFile.fromTreeUri(a, treeUri) }.getOrNull()
            if (root == null || !root.isDirectory) {
                appendGtp("无法读取所选文件夹（请用系统文件选择器里的「使用此文件夹」）")
                return@launch
            }
            val files = mutableListOf<DocumentFile>()
            fun walk(dir: DocumentFile, depth: Int) {
                if (depth > 8) return
                val children = runCatching { dir.listFiles() }.getOrNull() ?: return
                for (c in children) {
                    if (c.isDirectory) walk(c, depth + 1)
                    else if (c.isFile) files.add(c)
                }
            }
            walk(root, 0)

            val rt = runtimesDir()
            val hex = File(rt, "hexagon")
            val libDir = File(a.filesDir, "lib")
            val skip = listOf(
                "libkatago", "libpython", "libsdl2", "libopencv", "libmain.so",
                "libimgtosgf", "libleelaz",
            )
            val candidates = files.filter { f ->
                val n = f.name?.lowercase() ?: ""
                (n.endsWith(".so") || n.endsWith(".cat")) && skip.none { n.startsWith(it) }
            }
            if (candidates.isEmpty()) {
                appendGtp("所选文件夹里没找到 .so/.cat（共 ${files.size} 个文件）：请确认选的是解压出的 runtime 文件夹")
                refreshRuntimeStatus()
                return@launch
            }
            _ui.update { it.copy(runtimeBusy = true, runtimeStatus = "导入中… 0/${candidates.size}") }
            var host = 0
            var hexN = 0
            var skipped = 0
            var failed = 0
            try {
                var idx = 0
                for (doc in candidates) {
                    idx++
                    val name = doc.name ?: continue
                    val lower = name.lowercase()
                    val uri = doc.uri
                    val kind = classifyRuntimeFile(a, uri, name)
                    val isDsp = kind == ElfKind.HEXAGON_DSP || lower.endsWith(".cat")
                    val dest = when {
                        lower.startsWith("libcdsprpc") && !isDsp -> File(libDir, name)
                        isDsp -> File(hex, name)
                        else -> File(rt, name)
                    }
                    try {
                        val size = doc.length()
                        if (dest.isFile && size > 0 && dest.length() == size) {
                            skipped++
                        } else {
                            dest.parentFile?.mkdirs()
                            val input = a.contentResolver.openInputStream(uri)
                                ?: throw IllegalStateException("无法打开")
                            input.use { i -> dest.outputStream().use { o -> i.copyTo(o) } }
                        }
                        if (isDsp) hexN++ else host++
                    } catch (e: Exception) {
                        failed++
                        appendGtp("导入失败 $name: ${e.message}")
                    }
                    if (idx % 5 == 0 || idx == candidates.size) {
                        _ui.update {
                            it.copy(runtimeStatus = "导入中… $idx/${candidates.size}（host $host / hexagon $hexN，跳过同大小 $skipped）")
                        }
                    }
                }
                normalizeRuntimeLayout()
                syncHexagonToModels(rt, a)
                stageFastRpcIfNeeded()
                appendGtp("运行库文件夹导入: host $host, hexagon $hexN, 同大小跳过 $skipped, 失败 $failed")
            } finally {
                _ui.update { it.copy(runtimeBusy = false) }
            }
            refreshRuntimeStatus()
            appendGtp("运行库状态: ${_ui.value.runtimeStatus}")
        }
    }

    private fun runSequence(cmds: List<String>) {
        val f = facade ?: run { showError("引擎尚未启动，请先点「启动」"); return }
        if (_ui.value.busy) return
        _ui.update { it.copy(busy = true) }
        viewModelScope.launch(Dispatchers.IO) {
            val sb = StringBuilder()
            for (cmd in cmds) {
                appendGtp("→ $cmd")
                val text = formatOutcome(f.request(cmd))
                sb.append(cmd).append(" ⇒ ").append(text).append('\n')
                appendGtp("← ${text.take(300)}")
            }
            _ui.update { it.copy(busy = false, lastGtpResponse = sb.toString().trim()) }
            refreshLogs()
        }
    }

    private fun formatOutcome(o: GtpOutcome): String = when (o) {
        is GtpOutcome.Reply -> if (o.lines.isEmpty()) "(ok)" else o.text
        is GtpOutcome.Failure -> "错误: ${o.message}"
        is GtpOutcome.TimedOut -> "超时（${o.timeoutMs} ms）"
        is GtpOutcome.Broken -> "断开: ${o.reason}"
    }

    private fun describeEnd(end: StreamEnd): String = when (end) {
        is StreamEnd.Completed -> "Completed(${end.terminalLine ?: "无终局行"})"
        is StreamEnd.Failed -> "Failed(${end.message})"
        is StreamEnd.Broken -> "Broken(${end.reason})"
    }

    private fun showError(msg: String) {
        _ui.update { it.copy(lastGtpResponse = msg) }
        appendGtp("! $msg")
    }

    private fun appendGtp(line: String) {
        val list: List<String>
        synchronized(gtpLock) {
            gtpEntries.addLast(line.take(300))
            while (gtpEntries.size > 20) gtpEntries.removeFirst()
            list = gtpEntries.toList()
        }
        _ui.update { it.copy(gtpLog = list) }
    }

    private fun refreshLogs() {
        val f = facade ?: return
        val fmt = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
        val lines = f.logs.takeLast(80).map { e ->
            "${fmt.format(Date(e.atMs))} ${e.source}/${e.level} ${e.text}"
        }
        _ui.update { it.copy(engineLogs = lines, pid = f.pid) }
    }

    private fun refreshModelSummary() {
        val model = File(_ui.value.modelPath.trim())
        val dir = model.absoluteFile.parentFile
        val base = model.name.removeSuffix(".bin.gz")
        val candidates = listOfNotNull(
            model.takeIf { it.name.endsWith(".bin.gz") && it.isFile },
            dir?.let { File(it, "$base.dlc") }?.takeIf { it.isFile },
            dir?.let { File(it, "$base.tflite") }?.takeIf { it.isFile },
        )
        val summary = when (val r = ModelValidator.validate(candidates)) {
            is ValidationResult.Valid -> {
                val p = r.pkg
                buildString {
                    append("后端=${p.backend} · ")
                    append(if (p.weightKind == WeightKind.STUB) "存根" else "真权重")
                    append(" · ").append(if (p.runnable) "可运行" else "不可运行")
                    append(" · 19路=").append(p.supports19)
                    if (p.requiresForceMaxNNSize) append(" · 需gtpForceMaxNNSize")
                    if (p.requiresHumanProfile) append(" · 需humanSLProfile")
                    append(" · ").append(formatBytes(p.sizeBytes))
                }
            }
            is ValidationResult.Invalid -> "校验失败：${r.message}"
        }
        _ui.update { it.copy(modelSummary = summary) }
    }

    // ------------------------------------------------------------ 诊断报告

    fun exportDiagnostics() {
        val app = getApplication<Application>()
        val ui = _ui.value
        val nativeLib = app.applicationInfo.nativeLibraryDir
        val engine = File(nativeLib, "libkatago.so")
        val mess = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
        val sb = StringBuilder()
        sb.appendLine("GoNPU M0 诊断报告  $mess")
        sb.appendLine("App: ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}) · minSdk 29")
        sb.appendLine("系统: Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) · ${Build.MANUFACTURER} ${Build.MODEL}")
        sb.appendLine("ABI: ${Build.SUPPORTED_ABIS.joinToString()}")
        sb.appendLine("SoC: ${ui.socSummary} · hardware=${Build.HARDWARE} board=${Build.BOARD}")
        sb.appendLine("引擎状态: ${ui.state} · pid=${ui.pid}")
        sb.appendLine("引擎二进制: $engine (exists=${engine.exists()})")
        sb.appendLine("模型: ${ui.modelPath}")
        sb.appendLine("模型判定: ${ui.modelSummary}")
        sb.appendLine("配置到引擎的选项: forceMaxNNSize=${ui.forceMaxNn} humanProfile=${ui.humanProfile.ifBlank { "-" }} fastTimeouts=${ui.fastTimeouts}")
        sb.appendLine("分析: frames=${ui.analyzeFrames} lastEnd=${ui.lastAnalyzeEnd} terminal=${ui.lastTerminal}")
        sb.appendLine("运行库状态: ${ui.runtimeStatus} · ${missingRuntimeSummary()}")
        sb.appendLine("失败提示: ${ui.failureHint.ifEmpty { "-" }}")
        sb.appendLine("最近 GTP 响应:")
        sb.appendLine(ui.lastGtpResponse.take(600).prependIndent("  "))
        sb.appendLine("运行库探测:")
        val rtDir = runtimesDir()
        val (hostCnt, hexCnt) = runtimeCounts()
        val htp = htpVersion ?: 73
        sb.appendLine("运行库目录: host=$hostCnt 个, runtimes/hexagon=$hexCnt 个, files/lib/libcdsprpc=" +
            File(app.filesDir, "lib/libcdsprpc.so").exists())
        sb.appendLine("运行库核心文件:")
        for (rel in listOf(
            "libSNPE.so", "libSnpeHtpV${htp}Stub.so", "libSnpeHtpPrepare.so",
            "libQnnSystem.so", "libQnnHtp.so", "libQnnHtpV${htp}Stub.so", "libQnnHtpPrepare.so",
            "libc++_shared.so", "libcalculator.so", "libhta_hexagon_runtime_snpe.so",
            "hexagon/libSnpeHtpV${htp}Skel.so", "hexagon/libsnpehtpv${htp}.cat",
            "hexagon/libQnnHtpV${htp}Skel.so", "hexagon/libqnnhtpv${htp}.cat",
            "hexagon/libQnnHtpNetRunExtensions.so",
        )) {
            sb.appendLine("  - $rel: " + File(rtDir, rel).isFile)
        }
        val appDirs = listOf(
            File(app.filesDir, "runtimes").absolutePath,
            File(app.filesDir, "runtimes/hexagon").absolutePath,
        )
        for (c in EnvProbe.probeLibraries(htpVersion, appDirs)) {
            sb.appendLine("  - ${c.name}: " + (if (c.present) "存在 ${c.foundPath}" else "缺失"))
        }
        val recentLogs = facade?.logs?.takeLast(200).orEmpty()
        sb.appendLine("最近引擎日志（${recentLogs.size} 条）:")
        recentLogs.forEach { sb.appendLine("  ${it.source}/${it.level} " + it.text.take(600)) }
        sb.appendLine("最近 GTP 记录:")
        ui.gtpLog.forEach { sb.appendLine("  $it") }
        ui.lastCrash?.let {
            sb.appendLine("上次崩溃记录（截断）:")
            sb.appendLine(it.take(3000).prependIndent("  "))
        }
        _ui.update { it.copy(diagnostics = sb.toString()) }
    }

    private fun detectSoc(): String? {
        val socModel = if (Build.VERSION.SDK_INT >= 31) Build.SOC_MODEL else null
        val cpuinfoHardware = runCatching {
            File("/proc/cpuinfo").takeIf { it.canRead() }?.useLines { lines ->
                lines.firstOrNull { it.startsWith("Hardware", ignoreCase = true) }
            }
        }.getOrNull()
        return SocMapper.extractSoc(socModel, Build.HARDWARE, Build.BOARD, cpuinfoHardware)
    }

    private fun formatBytes(v: Long): String = when {
        v >= 1024L * 1024L -> String.format(Locale.US, "%.1f MB", v / (1024.0 * 1024.0))
        v >= 1024L -> String.format(Locale.US, "%.0f KB", v / 1024.0)
        else -> "$v B"
    }

    private fun startTicker() {
        viewModelScope.launch {
            while (isActive) {
                val st = _ui.value.state
                if ((st is EngineState.Launching || st is EngineState.Warming) && warmStartAtMs >= 0) {
                    val sec = ((SystemClock.elapsedRealtime() - warmStartAtMs) / 1000L).toInt()
                    if (sec != _ui.value.elapsedSec) _ui.update { it.copy(elapsedSec = sec) }
                }
                delay(500L)
            }
        }
    }

    override fun onCleared() {
        val f = facade
        if (f != null) {
            Thread({ runCatching { f.shutdown() } }, "engine-shutdown").apply {
                isDaemon = true
                start()
            }
        }
        super.onCleared()
    }
}
