package com.gonpu.app

import android.app.Application
import android.content.Context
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
import com.gonpu.engine.config.GenConfigRequest
import com.gonpu.engine.config.GenConfigResult
import com.gonpu.engine.config.GenConfigRunner
import com.gonpu.engine.config.Timeouts
import com.gonpu.engine.env.ElfArch
import com.gonpu.engine.env.ElfKind
import com.gonpu.engine.env.EnvProbe
import com.gonpu.engine.env.SocMapper
import com.gonpu.engine.failure.FailureClassifier
import com.gonpu.engine.game.GameTree
import com.gonpu.engine.game.GoGame
import com.gonpu.engine.game.NodeAnalysis
import com.gonpu.engine.game.TreeLayout
import com.gonpu.engine.game.PlayResult
import com.gonpu.engine.game.Stone
import com.gonpu.engine.game.TreeRow
import com.gonpu.engine.analyze.RootInfo
import com.gonpu.engine.gtp.GtpOutcome
import com.gonpu.engine.log.LogEntry
import com.gonpu.engine.log.LogLevel
import com.gonpu.engine.gtp.StreamEnd
import com.gonpu.engine.model.ModelValidator
import com.gonpu.engine.model.ValidationResult
import com.gonpu.engine.model.WeightKind
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt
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
import kotlinx.coroutines.withContext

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
    /** 实时分析速度（visits/s，按帧间 visits 增量平滑估算；未分析时为 null）。 */
    val visitsPerSec: Int? = null,
    val lastAnalyzeEnd: String = "",
    val lastTerminal: String = "",
    val lastCrash: String? = null,
    val storageHint: String = "",
    val runtimeStatus: String = "",
    val runtimeBusy: Boolean = false,
    val failureHint: String = "",
    val requiresHumanProfile: Boolean = false,
    /** 模型调优（genconfig）状态。 */
    val tuningModel: String = "",
    val tuningRunning: Boolean = false,
    val tuningLog: String = "",
    val tuningMessage: String = "",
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
    val aiSeconds: Int = 10,
    val aiMode: String = "time",
    val aiVisits: Int = 1000,
    val twoPlayer: Boolean = false,
    val aiThinking: Boolean = false,
    val analyzeOn: Boolean = true,
    val showOwnership: Boolean = false,
    val showCandidates: Boolean = false,
    val busy: Boolean = false,
    val status: String = "",
    val result: String? = null,
    /** 终局估计文案（「结束数子」后弹出确认）；null 表示无。 */
    val estimate: String? = null,
)

/** 分析流请求的候选数（zhizi-web 变化图展示前 15 个选点）。 */
private const val ANALYSIS_MAX_MOVES = 15
private const val PREF_DEFAULT_MODEL = "default_model"

/** 变化预览的一颗子（半透明叠加在棋盘上，不写入棋谱）。 */
data class VariationStone(val x: Int, val y: Int, val color: Int, val number: Int)

/** 分析主页状态：棋谱树 + 导航 + 扩展主线曲线 + 变化预览（默认只开候选）。 */
data class AnalysisUiState(
    val cells: List<Int> = List(361) { 0 },
    val lastX: Int = -1,
    val lastY: Int = -1,
    val toMove: Int = 1,
    val moveNumber: Int = 0,
    val currentNodeId: Int = 0,
    val autoAlternate: Boolean = true,
    val brush: Int = 1,
    val analyzeOn: Boolean = true,
    val showOwnership: Boolean = false,
    val showCandidates: Boolean = true,
    val candidateCount: Int = 5,
    val canPrev: Boolean = false,
    val canNext: Boolean = false,
    val branchIndex: Int = 1,
    val branchCount: Int = 1,
    /** 扩展主线（root→当前→首选子节点到叶）上每个节点的黑方胜率；-1 表示未分析。 */
    val curve: List<Float> = emptyList(),
    /** 与 [curve] 一一对应的节点 id，点击曲线时跳转。 */
    val curveIds: List<Int> = emptyList(),
    /** 当前节点在 [curve] 中的下标（等于当前手数）。 */
    val curveCurrent: Int = 0,
    val hasAnalysis: Boolean = false,
    val autoAnalyze: Boolean = false,
    val layout: TreeLayout = TreeLayout(emptyList(), emptyList(), 0f, 0f),
    /** 变化图中选中的候选点（再次点击/切节点时清除）。 */
    val selectedCandidate: String? = null,
    val variationMoves: List<VariationStone> = emptyList(),
    val busy: Boolean = false,
    val status: String = "",
)

/** 模型管理页条目。 */
data class ModelEntry(
    val baseName: String,
    val stubPath: String,
    val summary: String,
    val runnable: Boolean,
    val isCurrent: Boolean,
    val requiresHumanProfile: Boolean,
    val requiresForceMaxNNSize: Boolean,
    val backend: String,
    val totalBytes: Long,
    val isDefault: Boolean = false,
    val hasTuned: Boolean = false,
    val tunedSummary: String = "",
)

/** 棋谱库条目（files/sgfs 目录下的 .sgf 文件）。 */
data class SgfEntry(
    val file: File,
    val name: String,
    val moves: Int,
    val date: String,
    val result: String,
    val isDraft: Boolean,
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
    private var facadeKey: String? = null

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
    private val treeLock = Any()
    private var tree = GameTree()
    /** 引擎棋盘当前对应的棋谱节点（-1 表示未知/需完整同步）。 */
    @Volatile
    private var syncedNodeId = -1
    @Volatile
    private var analysisActive = false
    @Volatile
    private var analysisSyncedOnce = false
    /** 当前分析流对应的棋谱节点 id（防止旧局面帧写到新节点/新界面）。 */
    @Volatile
    private var analysisTargetNodeId = -1
    private var analysisSyncJob: Job? = null
    private var autoAnalyzeJob: Job? = null
    private var lastRecordMs = 0L

    // ---- 模型管理 ----
    private val _models = MutableStateFlow<List<ModelEntry>>(emptyList())
    val models: StateFlow<List<ModelEntry>> = _models

    private val prefs = app.getSharedPreferences("gonpu", Context.MODE_PRIVATE)

    // ---- 设置（PRD §5.7） ----
    private val _settings = MutableStateFlow(loadSettings())
    val settings: StateFlow<AppSettings> = _settings

    // ---- 棋谱库 ----
    private val _sgfs = MutableStateFlow<List<SgfEntry>>(emptyList())
    val sgfs: StateFlow<List<SgfEntry>> = _sgfs
    private var currentHandicap = 0
    private var gameKomi = 7.5
    private var gameRules = "Chinese"
    private var lastDraftMoves = -1

    // ---- 实时速度（visits/s）----
    @Volatile
    private var lastAnalyzeVisits: Int = -1
    @Volatile
    private var lastAnalyzeAtMs: Long = 0L
    @Volatile
    private var smoothedSpeed: Float = 0f

    // ---- 调优（genconfig）----
    @Volatile
    private var tuneRunning = false
    @Volatile
    private var tuneCancel = false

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
        val savedDefault = prefs.getString(PREF_DEFAULT_MODEL, null)
        if (savedDefault != null && File(savedDefault).isFile) {
            _ui.update { it.copy(modelPath = savedDefault) }
        } else {
            autoDetectModel()
        }
        readLastCrash()
        refreshModelSummary()
        refreshRuntimeStatus()
        refreshModels()
        val st = _settings.value
        _analysis.update { it.copy(showOwnership = st.showOwnership, candidateCount = st.candidateCount) }
        _game.update {
            it.copy(
                humanColor = st.playerColor,
                aiSeconds = st.aiSeconds,
                aiMode = st.aiMode,
                aiVisits = st.aiVisits,
                twoPlayer = st.twoPlayer,
            )
        }
        refreshSgfs()
        startTicker()
    }

    // ------------------------------------------------------------ 设置读写

    private fun loadSettings(): AppSettings {
        val d = AppSettings()
        fun dbl(k: String, def: Double): Double = prefs.getString(k, null)?.toDoubleOrNull() ?: def
        fun int(k: String, def: Int): Int = prefs.getString(k, null)?.toIntOrNull() ?: def
        fun bool(k: String, def: Boolean): Boolean = prefs.getString(k, null)?.toBooleanStrictOrNull() ?: def
        fun str(k: String, def: String): String = prefs.getString(k, null) ?: def
        return AppSettings(
            komi = dbl("s_komi", d.komi),
            rules = str("s_rules", d.rules),
            playerColor = int("s_playerColor", d.playerColor),
            handicap = int("s_handicap", d.handicap),
            twoPlayer = bool("s_twoPlayer", d.twoPlayer),
            aiMode = str("s_aiMode", d.aiMode),
            aiSeconds = int("s_aiSeconds", d.aiSeconds),
            aiVisits = int("s_aiVisits", d.aiVisits),
            analyzeIntervalMs = int("s_analyzeIntervalMs", d.analyzeIntervalMs),
            candidateCount = int("s_candidateCount", d.candidateCount),
            showOwnership = bool("s_showOwnership", d.showOwnership),
            pvLength = int("s_pvLength", d.pvLength),
            threads = int("s_threads", d.threads),
            nnCachePow = int("s_nnCachePow", d.nnCachePow),
            pondering = bool("s_pondering", d.pondering),
            firstLoadTimeoutSec = int("s_firstLoadTimeoutSec", d.firstLoadTimeoutSec),
            logLevel = str("s_logLevel", d.logLevel),
        ).normalized()
    }

    private fun saveSettings(s: AppSettings) {
        prefs.edit()
            .putString("s_komi", s.komi.toString())
            .putString("s_rules", s.rules)
            .putString("s_playerColor", s.playerColor.toString())
            .putString("s_handicap", s.handicap.toString())
            .putString("s_twoPlayer", s.twoPlayer.toString())
            .putString("s_aiMode", s.aiMode)
            .putString("s_aiSeconds", s.aiSeconds.toString())
            .putString("s_aiVisits", s.aiVisits.toString())
            .putString("s_analyzeIntervalMs", s.analyzeIntervalMs.toString())
            .putString("s_candidateCount", s.candidateCount.toString())
            .putString("s_showOwnership", s.showOwnership.toString())
            .putString("s_pvLength", s.pvLength.toString())
            .putString("s_threads", s.threads.toString())
            .putString("s_nnCachePow", s.nnCachePow.toString())
            .putString("s_pondering", s.pondering.toString())
            .putString("s_firstLoadTimeoutSec", s.firstLoadTimeoutSec.toString())
            .putString("s_logLevel", s.logLevel)
            .apply()
    }

    /** 更新设置并持久化；引擎相关项（线程/cache/pondering/PV/超时）在下次启动生效。 */
    fun updateSettings(new: AppSettings) {
        val s = new.normalized()
        saveSettings(s)
        _settings.value = s
        _analysis.update { it.copy(showOwnership = s.showOwnership, candidateCount = s.candidateCount) }
        _game.update {
            it.copy(
                humanColor = s.playerColor,
                aiSeconds = s.aiSeconds,
                aiMode = s.aiMode,
                aiVisits = s.aiVisits,
                twoPlayer = s.twoPlayer,
            )
        }
        refreshLogs()
    }

    fun resetSettings() = updateSettings(AppSettings())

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
        if (_ui.value.requiresHumanProfile && _ui.value.humanProfile.isBlank()) {
            showError("该模型是 HumanSL 人味模型：请先在「模型」页选择人味段位（humanSLProfile）再启动")
            return
        }
        warmStartAtMs = SystemClock.elapsedRealtime()
        _ui.update {
            it.copy(
                busy = true, elapsedSec = 0, lastTerminal = "", lastAnalyzeEnd = "",
                analyze = null, analyzeFrames = 0,
            )
        }
        syncedNodeId = -1
        analysisTargetNodeId = -1
        resetAnalyzeSpeed()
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
        autoAnalyzeJob?.cancel()
        syncedNodeId = -1 // 对弈会用同一个引擎棋盘重置局面
        _analysis.update {
            it.copy(autoAnalyze = false, selectedCandidate = null, variationMoves = emptyList())
        }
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

    /** 开新局：清空本地棋局 + 重置引擎棋盘（按设置贴目/规则/让子/执子）+ 启动分析流。 */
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
                _game.update { it.copy(busy = true, result = null, estimate = null, status = "开始新局…", aiThinking = false) }
                try {
                    gameGeneration++
                    stopActiveLocked(f)
                    if (gameStarted && goGame.moveCount > 0 && _game.value.result == null) {
                        saveGameToLibraryLocked("?") // 上一局未完成也存入棋谱库
                    } else if (gameStarted && goGame.moveCount > 0) {
                        File(sgfsDir(), "_draft.sgf").delete()
                    }
                    val st = _settings.value
                    gameKomi = st.komi
                    gameRules = st.rules
                    currentHandicap = st.handicap.coerceIn(0, 9)
                    goGame = GoGame()
                    if (!resetBoardLocked(f)) {
                        _game.update { it.copy(status = "初始化棋盘失败：引擎无响应") }
                        return@withLock
                    }
                    if (currentHandicap > 0) {
                        val pts = lastHandicapVertices.mapNotNull { Coord.fromGtp(it) }
                        if (pts.isNotEmpty()) goGame.setupStones(pts, Stone.BLACK, Stone.WHITE)
                    }
                    gameStarted = true
                    lastDraftMoves = -1
                    _ui.update { it.copy(analyzeFrames = 0, analyze = null, lastAnalyzeEnd = "", lastTerminal = "") }
                    val startMsg = buildString {
                        append("新局开始：")
                        if (st.twoPlayer) append("双人对弈，黑方先行")
                        else append("你执").append(if (st.playerColor == 2) "白" else "黑")
                        if (st.handicap > 0) append(" · 让 ${st.handicap} 子（白先）")
                        append(" · 贴 ").append(formatKomi(st.komi)).append(" · ").append(st.rules)
                    }
                    publishLocked(status = startMsg, result = null, estimate = null)
                    if (!isHumanTurn(goGame.sideToMove.code)) {
                        launchAiLocked(f)
                    } else {
                        startAnalysisLocked(f)
                    }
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
        if (!g.twoPlayer && g.toMove != g.humanColor) {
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
                    appendGtp("引擎拒绝落子: ${formatOutcome(out)}")
                    publishLocked(status = "引擎未接受这手，详见调试页日志")
                    startAnalysisLocked(f)
                    return@withLock
                }
                appendGtp("→ play ${mv.color.gtp} $vertex")
                publishLocked(status = "${stoneName(mv.color)} $vertex（第 ${goGame.moveCount} 手）")
                if (!isHumanTurn(goGame.sideToMove.code)) {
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
        if (!g.twoPlayer && g.toMove != g.humanColor) {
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
                    appendGtp("引擎拒绝停一手: ${formatOutcome(out)}")
                    publishLocked(status = "引擎未接受停一手操作")
                    return@withLock
                }
                goGame.pass()
                publishLocked(status = "${stoneName(color)} 停一手")
                if (isHumanTurn(goGame.sideToMove.code)) {
                    if (twoPasses()) {
                        val est = computeEstimateLocked()
                        _game.update { it.copy(estimate = "双方连续停一手 · $est", status = "双方连续停一手：$est") }
                        stopActiveLocked(f)
                    } else {
                        startAnalysisLocked(f)
                    }
                } else {
                    launchAiLocked(f)
                }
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
                val steps = when {
                    _settings.value.twoPlayer -> 1
                    goGame.sideToMove.code == humanColor() -> 2
                    else -> 1
                }.coerceAtMost(goGame.moveCount)
                repeat(steps) {
                    val out = f.request("undo")
                    if (out is GtpOutcome.Reply) goGame.undo()
                }
                publishLocked(status = "已悔棋（第 ${goGame.moveCount} 手）", result = null, estimate = null)
                if (!isHumanTurn(goGame.sideToMove.code)) {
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
                val human = humanColor()
                val re = if (human == 1) "W+R" else "B+R"
                val winner = if (human == 1) "白" else "黑"
                publishLocked(status = "你已认输", result = "你已认输，${winner}棋胜", estimate = null)
                saveGameToLibraryLocked(re)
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
                if (_settings.value.twoPlayer) {
                    _game.update { it.copy(status = "双人对弈不需要 AI 落子") }
                    return@withLock
                }
                if (goGame.sideToMove.code == humanColor()) {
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

    fun setAiSeconds(sec: Int) = updateSettings(_settings.value.copy(aiSeconds = sec.coerceIn(1, 60)))

    fun setAiVisits(visits: Int) = updateSettings(_settings.value.copy(aiVisits = visits.coerceIn(50, 100000)))

    fun setAiMode(mode: String) =
        updateSettings(_settings.value.copy(aiMode = if (mode == "visits") "visits" else "time"))

    // ---- 终局估计（仅展示估计结果，不做精确数子） ----

    fun requestEndEstimate() {
        if (_game.value.result != null || _game.value.busy) return
        viewModelScope.launch(Dispatchers.IO) {
            gameMutex.withLock {
                val est = computeEstimateLocked()
                _game.update { it.copy(estimate = est, status = "终局估计：$est（确认结束 或 继续下）") }
                stopActiveLockedIf(facade)
            }
        }
    }

    fun confirmEnd() {
        viewModelScope.launch(Dispatchers.IO) {
            gameMutex.withLock {
                val est = _game.value.estimate ?: computeEstimateLocked()
                gameGeneration++
                _game.update { it.copy(aiThinking = false) }
                publishLocked(status = "对局结束", result = est, estimate = null)
                saveGameToLibraryLocked(estimateToRe(est))
            }
        }
    }

    fun dismissEstimate() {
        if (_game.value.estimate == null) return
        _game.update { it.copy(estimate = null, status = "继续对弈") }
        val f = facade ?: return
        viewModelScope.launch(Dispatchers.IO) {
            gameMutex.withLock {
                if (f.state is EngineState.Ready && _game.value.result == null && _game.value.analyzeOn) {
                    startAnalysisLocked(f)
                }
            }
        }
    }

    private fun stopActiveLockedIf(f: EngineFacade?) {
        if (f != null) stopActiveLocked(f)
    }

    private fun computeEstimateLocked(): String {
        val lead = _ui.value.analyze?.rootScoreLead
        if (lead != null) {
            val stm = goGame.sideToMove
            val blackLead = if (stm == Stone.BLACK) lead else -lead
            return if (blackLead >= 0) String.format(Locale.US, "黑领先 %.1f 目", blackLead)
            else String.format(Locale.US, "白领先 %.1f 目", -blackLead)
        }
        return "暂无分析数据（等分析跑一会儿再试，或继续下）"
    }

    private fun estimateToRe(est: String): String = when {
        est.contains("黑领先") -> "B+" + (Regex("([0-9.]+)").find(est)?.value ?: "")
        est.contains("白领先") -> "W+" + (Regex("([0-9.]+)").find(est)?.value ?: "")
        else -> "?"
    }

    private fun twoPasses(): Boolean {
        val m = goGame.moves
        return m.size >= 2 &&
            m[m.size - 1].vertex.equals("pass", true) &&
            m[m.size - 2].vertex.equals("pass", true)
    }

    private fun humanColor(): Int = if (_settings.value.playerColor == 2) 2 else 1

    private fun isHumanTurn(sideCode: Int): Boolean =
        _settings.value.twoPlayer || sideCode == humanColor()

    private fun formatKomi(v: Double): String =
        if (v == v.toLong().toDouble()) String.format(Locale.US, "%.1f", v) else v.toString()

    // ---- 对弈内部工具 ----

    private fun engineAlive(st: EngineState): Boolean =
        st is EngineState.Ready || st is EngineState.Analyzing || st is EngineState.Searching

    private fun stopActiveLocked(f: EngineFacade) {
        if (f.state is EngineState.Analyzing || f.state is EngineState.Searching) {
            f.cancelActive(1000)
        }
    }

    private var lastHandicapVertices: List<String> = emptyList()

    private fun resetBoardLocked(f: EngineFacade): Boolean {
        for (cmd in listOf(
            "boardsize 19",
            "clear_board",
            "komi ${formatKomi(gameKomi)}",
            "kata-set-rules $gameRules",
        )) {
            if (f.request(cmd) !is GtpOutcome.Reply) return false
        }
        lastHandicapVertices = emptyList()
        if (currentHandicap > 0) {
            val out = f.request("fixed_handicap $currentHandicap")
            if (out !is GtpOutcome.Reply) return false
            lastHandicapVertices = out.text.split(Regex("\\s+")).filter { it.isNotBlank() }
        }
        return true
    }

    private fun publishLocked(
        status: String? = null,
        result: String? = _game.value.result,
        aiThinking: Boolean = _game.value.aiThinking,
        estimate: String? = _game.value.estimate,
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
                humanColor = humanColor(),
                aiSeconds = _settings.value.aiSeconds,
                aiMode = _settings.value.aiMode,
                aiVisits = _settings.value.aiVisits,
                twoPlayer = _settings.value.twoPlayer,
                status = status ?: it.status,
                result = result,
                aiThinking = aiThinking,
                estimate = estimate,
            )
        }
        saveDraftIfNeededLocked()
    }

    private fun startAnalysisLocked(f: EngineFacade) {
        val g = _game.value
        if (!g.analyzeOn || g.result != null) return
        if (f.state !is EngineState.Ready) return
        val color = goGame.sideToMove.gtp
        val interval = _settings.value.analyzeIntervalMs
        if (f.startAnalyze(color, intervalMs = interval, maxMoves = 5)) {
            appendGtp("→ kata-analyze $color ${interval / 10} …")
        }
    }

    /** 调用方需持有 [gameMutex]。 */
    private fun launchAiLocked(f: EngineFacade) {
        val aiColor = goGame.sideToMove
        val st = _settings.value
        val limitText: String
        if (st.aiMode == "visits") {
            f.request("kata-time_settings none")
            val r = f.request("kata-set-param maxVisits ${st.aiVisits.coerceIn(50, 100000)}")
            if (r !is GtpOutcome.Reply) appendGtp("设置 maxVisits 失败: ${formatOutcome(r)}")
            limitText = "${st.aiVisits} visits"
        } else {
            val sec = st.aiSeconds.coerceIn(1, 60)
            f.request("kata-set-param maxVisits") // 重置回内置默认
            f.request("kata-time_settings absolute $sec")
            limitText = "每步上限 ${sec}s"
        }
        _ui.update { it.copy(analyzeFrames = 0, analyze = null, lastAnalyzeEnd = "") }
        resetAnalyzeSpeed()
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
            publishLocked(status = "${stoneName(aiColor)} 思考中…（$limitText）", aiThinking = true)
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
                                    val re = if (aiColor == Stone.BLACK) "W+R" else "B+R"
                                    publishLocked(
                                        status = "${stoneName(aiColor)} 认输",
                                        result = "${stoneName(aiColor)}认输，${winner}棋胜",
                                        estimate = null,
                                    )
                                    saveGameToLibraryLocked(re)
                                }
                                vertex.equals("pass", true) -> {
                                    f?.request("play ${aiColor.gtp} pass")
                                    goGame.pass()
                                    publishLocked(status = "${stoneName(aiColor)} 停一手")
                                    if (twoPasses()) {
                                        val est = computeEstimateLocked()
                                        _game.update { it.copy(estimate = "双方连续停一手 · $est", status = "双方连续停一手：$est") }
                                    } else {
                                        afterAiMoveLocked(f)
                                    }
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
                is StreamEnd.Failed -> {
                    appendGtp("搜索被拒: ${end.message}")
                    publishLocked(status = "AI 搜索被引擎拒绝，详见调试页日志")
                }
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
        if (isHumanTurn(goGame.sideToMove.code)) {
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
            if (!isHumanTurn(goGame.sideToMove.code)) {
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
            if (analysisActive) return@withLock // 在分析页签时不要抢占棋盘，切回对弈页会重新同步
            resyncToEngineLocked(f)
        }
    }

    // ------------------------------------------------------------ 分析主页（棋谱树 + play + 曲线）

    /** 进入「分析」页签：把引擎同步到当前节点（增量 undo/play）并开始分析。 */
    fun onAnalysisTabEnter() {
        analysisActive = true
        analysisSyncJob?.cancel()
        analysisSyncJob = viewModelScope.launch(Dispatchers.IO) {
            analysisMutex.withLock {
                if (!analysisActive) return@withLock
                val f = facade
                if (f == null || !engineAlive(f.state)) {
                    _ui.update { it.copy(analyze = null, analyzeFrames = 0) }
                    _analysis.update { it.copy(status = notReadyMessage()) }
                    return@withLock
                }
                stopActiveLocked(f)
                publishTreeLocked()
                val id = currentTreeId()
                if (syncEngineToNodeLocked(f, id)) {
                    analysisSyncedOnce = true
                    startAnalyzeAtCurrentLocked(f)
                }
            }
        }
    }

    /** 进入「调试」页签：暂停分析/对弈流，避免与手工 GTP 命令抢事务。 */
    fun onDebugTabEnter() {
        analysisActive = false
        analysisSyncJob?.cancel()
        autoAnalyzeJob?.cancel()
        syncedNodeId = -1 // 调试页可能发任意 GTP 命令，引擎棋盘状态不可信
        _analysis.update { it.copy(autoAnalyze = false, selectedCandidate = null, variationMoves = emptyList()) }
        viewModelScope.launch(Dispatchers.IO) {
            gameMutex.withLock {
                val f = facade ?: return@withLock
                if (f.state is EngineState.Analyzing || f.state is EngineState.Searching) {
                    stopActiveLocked(f)
                }
            }
        }
    }

    /** 停留在「分析」页签期间引擎变成 Ready：仅在尚未同步过（首启/异常恢复）时重同步。 */
    fun onAnalysisEngineReady() {
        if (analysisActive && !analysisSyncedOnce) onAnalysisTabEnter()
    }

    /** 由帧间 visits 增量估算实时速度（visits/s），带指数平滑；2 秒无增长视为 0。 */
    private fun computeAnalyzeSpeed(snap: AnalyzeSnapshot): Int? {
        val v = snap.rootVisits ?: return _ui.value.visitsPerSec
        val t = snap.updatedAtMs
        if (t <= 0L) return _ui.value.visitsPerSec
        val pv = lastAnalyzeVisits
        val pt = lastAnalyzeAtMs
        if (pv < 0 || pt <= 0L) {
            lastAnalyzeVisits = v
            lastAnalyzeAtMs = t
            return _ui.value.visitsPerSec
        }
        if (v > pv && t > pt) {
            val inst = (v - pv) * 1000f / (t - pt).toFloat()
            smoothedSpeed = if (smoothedSpeed <= 0f) inst else smoothedSpeed * 0.55f + inst * 0.45f
            lastAnalyzeVisits = v
            lastAnalyzeAtMs = t
            return smoothedSpeed.roundToInt().coerceAtLeast(0)
        }
        if (t - lastAnalyzeAtMs > 2000L) {
            smoothedSpeed = 0f
            lastAnalyzeVisits = v
            lastAnalyzeAtMs = t
            return 0
        }
        return _ui.value.visitsPerSec
    }

    private fun resetAnalyzeSpeed() {
        lastAnalyzeVisits = -1
        lastAnalyzeAtMs = 0L
        smoothedSpeed = 0f
        if (_ui.value.visitsPerSec != null) _ui.update { it.copy(visitsPerSec = null) }
    }

    private fun currentTreeId(): Int = synchronized(treeLock) { tree.currentId }

    /** 引擎当前不可用时的准确提示（不再让界面误显示"分析中"）。 */
    private fun notReadyMessage(): String {
        val f = facade ?: return "引擎未启动：请先点「启动引擎」"
        return when (val st = f.state) {
            is EngineState.Failed -> "引擎启动失败：${st.kind}"
            is EngineState.Launching, is EngineState.Warming -> "引擎启动中…"
            is EngineState.Stopped -> "引擎已停止"
            EngineState.Unconfigured -> "引擎未启动：请先点「启动引擎」"
            else -> "引擎未就绪：请先点「启动引擎」"
        }
    }

    /** 点击棋盘落子（play 指令；默认黑白交替，可切手动颜色）。 */
    fun onAnalysisTap(x: Int, y: Int) {
        if (x !in 0 until 19 || y !in 0 until 19) return
        startAnalysisPlay(Coord.toGtp(x, y), forceColor = null)
    }

    /**
     * 变化图里点选候选：只把 PV 作为半透明预览叠在棋盘上（不落子）；
     * 再点同一候选取消；点棋盘对应点才真正落子形成变化。
     */
    fun analysisSelectCandidate(move: String) {
        val a = _analysis.value
        if (a.selectedCandidate == move) {
            _analysis.update { it.copy(selectedCandidate = null, variationMoves = emptyList()) }
            return
        }
        val cands = _ui.value.analyze?.moves.orEmpty().sortedBy { it.order ?: Int.MAX_VALUE }
        val mv = cands.firstOrNull { it.move == move } ?: return
        val pv = if (mv.pv.isEmpty()) listOf(mv.move) else mv.pv
        val stones = ArrayList<VariationStone>()
        var color = a.toMove
        for ((idx, v) in pv.take(10).withIndex()) {
            val p = Coord.fromGtp(v) ?: break
            stones.add(VariationStone(p.first, p.second, color, idx + 1))
            color = if (color == 1) 2 else 1
        }
        if (stones.isEmpty()) return
        _analysis.update { it.copy(selectedCandidate = move, variationMoves = stones) }
    }

    private fun clearVariation() {
        if (_analysis.value.selectedCandidate != null || _analysis.value.variationMoves.isNotEmpty()) {
            _analysis.update { it.copy(selectedCandidate = null, variationMoves = emptyList()) }
        }
    }

    private fun startAnalysisPlay(vertex: String, forceColor: Stone?) {
        analysisSyncJob?.cancel()
        analysisSyncJob = viewModelScope.launch(Dispatchers.IO) {
            analysisMutex.withLock {
                if (!analysisActive) return@withLock
                val f = facade
                if (f == null || !engineAlive(f.state)) {
                    _analysis.update { it.copy(status = notReadyMessage()) }
                    return@withLock
                }
                stopActiveLocked(f)
                if (!syncEngineToNodeLocked(f, currentTreeId())) return@withLock
                val color = forceColor ?: synchronized(treeLock) {
                    val st = _analysis.value
                    if (st.autoAlternate) tree.colorToMove() else if (st.brush == 2) Stone.WHITE else Stone.BLACK
                }
                // 当前节点已有同色同点的子节点：直接跳到该变化，不重复 play
                val existing = synchronized(treeLock) {
                    tree.get(tree.currentId).children.firstOrNull { cid ->
                        val n = tree.get(cid)
                        n.color == color && n.vertex.equals(vertex, ignoreCase = true)
                    }
                }
                if (existing != null) {
                    synchronized(treeLock) { tree.goto(existing) }
                    syncedNodeId = existing
                    clearVariation()
                    publishTreeLocked(status = "转到已有变化：${if (color == Stone.BLACK) "黑" else "白"} $vertex")
                    recordCurrentNodePlaceholder()
                    startAnalyzeAtCurrentLocked(f)
                    return@withLock
                }
                val out = f.request("play ${color.gtp} $vertex")
                if (out !is GtpOutcome.Reply) {
                    appendGtp("play ${color.gtp} $vertex 被拒: ${formatOutcome(out)}")
                    _analysis.update { it.copy(status = "引擎未接受这手（可能不合法），详见调试页日志") }
                    return@withLock
                }
                val newId = synchronized(treeLock) { tree.playAt(vertex, color) }
                syncedNodeId = newId
                clearVariation()
                publishTreeLocked(status = "${if (color == Stone.BLACK) "黑" else "白"} $vertex（第 ${synchronized(treeLock) { tree.depth() }} 手）")
                recordCurrentNodePlaceholder()
                startAnalyzeAtCurrentLocked(f)
            }
        }
    }

    private fun analysisNavigate(status: String? = null, op: () -> Unit) {
        if (!analysisActive) {
            _analysis.update { it.copy(status = "请等待引擎就绪") }
            return
        }
        analysisSyncJob?.cancel()
        analysisSyncJob = viewModelScope.launch(Dispatchers.IO) {
            analysisMutex.withLock {
                if (!analysisActive) return@withLock
                val f = facade
                if (f == null || !engineAlive(f.state)) {
                    _analysis.update { it.copy(status = notReadyMessage()) }
                    return@withLock
                }
                stopActiveLocked(f)
                synchronized(treeLock) { op() }
                clearVariation()
                publishTreeLocked(status)
                val id = currentTreeId()
                if (syncEngineToNodeLocked(f, id)) startAnalyzeAtCurrentLocked(f)
            }
        }
    }

    fun analysisFirst() = analysisNavigate { tree.first() }
    fun analysisPrev() = analysisNavigate { tree.undo() }
    fun analysisNext() = analysisNavigate { tree.next() }
    fun analysisLast() = analysisNavigate { tree.last() }
    fun analysisBranchPrev() = analysisNavigate { tree.branchPrev() }
    fun analysisBranchNext() = analysisNavigate { tree.branchNext() }

    /** 跳到任意节点（落子树点击 / 胜率曲线点击）。 */
    fun analysisGotoNode(nodeId: Int) = analysisNavigate { tree.goto(nodeId) }

    fun analysisBack5() = analysisNavigate {
        var i = 0
        while (i < 5 && tree.undo()) i++
    }

    fun analysisForward5() = analysisNavigate {
        var i = 0
        while (i < 5 && tree.next()) i++
    }

    /** 自动分析：当前节点已有分析结果且还有下一手时，每 1.5s 沿主线前进一步（参考 zhizi-web）。 */
    fun toggleAutoAnalyze() {
        val on = !_analysis.value.autoAnalyze
        _analysis.update { it.copy(autoAnalyze = on) }
        autoAnalyzeJob?.cancel()
        if (!on) return
        autoAnalyzeJob = viewModelScope.launch(Dispatchers.IO) {
            while (true) {
                delay(1500)
                if (!_analysis.value.autoAnalyze) break
                val (canAdvance, atLeaf) = synchronized(treeLock) {
                    val cur = tree.currentNode()
                    (cur.analysis != null && cur.children.isNotEmpty()) to cur.children.isEmpty()
                }
                if (atLeaf) {
                    _analysis.update { it.copy(autoAnalyze = false) }
                    break
                }
                if (canAdvance) {
                    analysisNavigate { tree.next() }
                    delay(400)
                }
            }
        }
    }

    fun analysisDeleteBranch() = analysisNavigate(status = "已删除当前分支") {
        tree.deleteCurrent()
    }

    /** 删除任意节点及其子树（落子树长按）。 */
    fun analysisDeleteNode(nodeId: Int) = analysisNavigate(status = "已删除分支") {
        tree.deleteNode(nodeId)
    }

    fun analysisClear() {
        analysisSyncJob?.cancel()
        analysisSyncJob = viewModelScope.launch(Dispatchers.IO) {
            analysisMutex.withLock {
                if (!analysisActive) return@withLock
                val f = facade ?: return@withLock
                if (engineAlive(f.state)) stopActiveLocked(f)
                synchronized(treeLock) { tree.reset() }
                syncedNodeId = -1
                clearVariation()
                publishTreeLocked(status = "已清空：新棋谱")
                if (engineAlive(f.state)) {
                    if (syncEngineToNodeLocked(f, 0)) startAnalyzeAtCurrentLocked(f)
                }
            }
        }
    }

    fun analysisToggleAlternate() = _analysis.update { it.copy(autoAlternate = !it.autoAlternate) }

    fun analysisSetBrush(code: Int) = _analysis.update { it.copy(brush = if (code == 2) 2 else 1) }

    fun analysisToggleAnalyze() {
        _analysis.update { it.copy(analyzeOn = !it.analyzeOn) }
        val on = _analysis.value.analyzeOn
        viewModelScope.launch(Dispatchers.IO) {
            analysisMutex.withLock {
                val f = facade
                if (f == null || !engineAlive(f.state)) {
                    _analysis.update { it.copy(status = notReadyMessage()) }
                    return@withLock
                }
                if (on) {
                    if (!syncEngineToNodeLocked(f, currentTreeId())) return@withLock
                    startAnalyzeAtCurrentLocked(f)
                } else if (f.state is EngineState.Analyzing) {
                    f.cancelActive(800)
                    _analysis.update { it.copy(status = "分析已关闭") }
                }
            }
        }
    }

    fun analysisToggleOwnership() = _analysis.update { it.copy(showOwnership = !it.showOwnership) }

    fun analysisToggleCandidates() = _analysis.update { it.copy(showCandidates = !it.showCandidates) }

    /**
     * 把引擎棋盘增量同步到 [targetId]：
     *  - 同一节点直接返回；
     *  - 否则找与当前同步节点的公共祖先，只 undo 差异步数，再逐手 play 差异部分
     *    （上一步/下一步 = 1 手；切换分支 = 1 undo + 1 play），不做整谱重放；
     *  - 只有引擎重置/导入棋谱/状态不明时才走一次 fullSync（clear_board + play 全路径）。
     */
    private suspend fun syncEngineToNodeLocked(f: EngineFacade, targetId: Int): Boolean {
        val cur = syncedNodeId
        if (cur == targetId && cur >= 0) return true
        val curExists = cur >= 0 && synchronized(treeLock) { tree.contains(cur) }
        if (!curExists) {
            syncedNodeId = -1
            return fullSyncLocked(f, targetId)
        }
        val pathA = synchronized(treeLock) { tree.pathIds(cur) }
        val pathB = synchronized(treeLock) { tree.pathIds(targetId) }
        if (pathA.isEmpty() || pathB.isEmpty() || pathA[0] != 0) {
            syncedNodeId = -1
            return fullSyncLocked(f, targetId)
        }
        var common = 0
        while (common < pathA.size && common < pathB.size && pathA[common] == pathB[common]) common++
        if (common == 0) {
            syncedNodeId = -1
            return fullSyncLocked(f, targetId)
        }
        val undoCount = pathA.size - common
        repeat(undoCount) {
            if (f.request("undo") !is GtpOutcome.Reply) {
                appendGtp("undo 失败，重置同步")
                syncedNodeId = -1
                return fullSyncLocked(f, targetId)
            }
        }
        for (i in common until pathB.size) {
            val n = synchronized(treeLock) { tree.get(pathB[i]) }
            val out = f.request("play ${n.color.gtp} ${n.vertex}")
            if (out !is GtpOutcome.Reply) {
                appendGtp("同步 play ${n.color.gtp} ${n.vertex} 被拒: ${formatOutcome(out)}")
                syncedNodeId = -1
                return fullSyncLocked(f, targetId)
            }
        }
        syncedNodeId = targetId
        return true
    }

    /** 引擎状态不明（重启/导入/清空）时重建棋盘：clear_board + 按路径 play。 */
    private suspend fun fullSyncLocked(f: EngineFacade, targetId: Int): Boolean {
        val st = _settings.value
        for (cmd in listOf(
            "boardsize 19",
            "clear_board",
            "komi ${formatKomi(st.komi)}",
            "kata-set-rules ${st.rules}",
        )) {
            if (f.request(cmd) !is GtpOutcome.Reply) {
                _analysis.update { it.copy(status = "引擎无响应（详见调试页）") }
                return false
            }
        }
        val path = synchronized(treeLock) { tree.pathIds(targetId) }
        for (i in 1 until path.size) {
            val n = synchronized(treeLock) { tree.get(path[i]) }
            val out = f.request("play ${n.color.gtp} ${n.vertex}")
            if (out !is GtpOutcome.Reply) {
                appendGtp("回放 play ${n.color.gtp} ${n.vertex} 被拒: ${formatOutcome(out)}")
                _analysis.update { it.copy(status = "回放棋谱失败（详见调试页日志）") }
                syncedNodeId = -1
                return false
            }
        }
        syncedNodeId = targetId
        return true
    }

    private fun startAnalyzeAtCurrentLocked(f: EngineFacade) {
        val a = _analysis.value
        val side = Stone.of(a.toMove)
        // 有记录过的分析就先展示（切回分支时无需等第一帧）
        val recorded = synchronized(treeLock) { tree.currentNode().analysis }
        if (recorded != null) {
            _ui.update {
                it.copy(
                    analyze = AnalyzeSnapshot(
                        boardArea = 361,
                        root = RootInfo(visits = recorded.visits, winrate = recorded.winrateStm, scoreLead = recorded.scoreLeadStm),
                        moves = recorded.candidates,
                        ownership = null,
                    ),
                )
            }
        } else {
            _ui.update { it.copy(analyze = null) }
        }
        val target = currentTreeId()
        analysisTargetNodeId = target
        lastRecordMs = 0
        resetAnalyzeSpeed()
        if (!a.analyzeOn) {
            _analysis.update { it.copy(status = "分析已关闭") }
            return
        }
        if (f.state !is EngineState.Ready) return
        val interval = _settings.value.analyzeIntervalMs
        if (f.startAnalyze(side.gtp, intervalMs = interval, maxMoves = ANALYSIS_MAX_MOVES)) {
            _analysis.update {
                it.copy(status = "分析中：第 ${a.moveNumber} 手 · 轮${if (side == Stone.BLACK) "黑" else "白"}")
            }
        } else {
            _analysis.update { it.copy(status = "分析启动失败（引擎未就绪或已有任务在跑）") }
        }
    }

    /** 新落子后先清掉上一节点的分析展示（随后 startAnalyzeAtCurrentLocked 会在有记录时回填）。 */
    private fun recordCurrentNodePlaceholder() {
        _ui.update { it.copy(analyze = null, analyzeFrames = 0) }
    }

    /** 分析流回调（读线程）：节流把当前分析写入「对应节点」（旧局面的过期帧丢弃）。 */
    private fun recordAnalysisSnapshot(s: AnalyzeSnapshot) {
        if (!analysisActive) return
        val root = s.root ?: return
        val target = analysisTargetNodeId
        if (target < 0) return
        val now = System.currentTimeMillis()
        if (now - lastRecordMs < 250) return
        lastRecordMs = now
        val na = NodeAnalysis(
            winrateStm = root.winrate,
            scoreLeadStm = root.scoreLead,
            visits = root.visits,
            candidates = s.moves.sortedBy { it.order ?: Int.MAX_VALUE }.take(ANALYSIS_MAX_MOVES),
        )
        synchronized(treeLock) {
            if (tree.currentId != target || !tree.contains(target)) return@synchronized
            tree.recordAnalysis(target, na)
            publishTreeLocked()
        }
    }

    /** 把棋谱树当前状态（棋盘/导航/扩展主线曲线/布局）发布到 UI。 */
    private fun publishTreeLocked(status: String? = null) {
        synchronized(treeLock) {
            val snap = tree.position()
            val cur = tree.currentNode()
            val path = tree.pathIds()
            val line = tree.extendedLineIds()
            val curve = line.map { id ->
                val n = tree.get(id)
                val side = if (n.color == Stone.EMPTY) Stone.BLACK else n.color.opponent
                val w = n.analysis?.winrateStm
                if (w == null) -1f else if (side == Stone.WHITE) 1f - w else w
            }
            val (bi, bc) = tree.branchPos()
            _analysis.update {
                it.copy(
                    cells = snap.cells,
                    lastX = snap.lastX,
                    lastY = snap.lastY,
                    toMove = tree.colorToMove().code,
                    moveNumber = tree.depth(),
                    currentNodeId = tree.currentId,
                    canPrev = cur.parent >= 0,
                    canNext = cur.children.isNotEmpty(),
                    branchIndex = bi,
                    branchCount = bc,
                    curve = curve,
                    curveIds = line,
                    curveCurrent = (path.size - 1).coerceAtLeast(0),
                    hasAnalysis = cur.analysis != null,
                    layout = tree.layout(),
                    status = status ?: it.status,
                )
            }
        }
    }

    // ---- SGF 导入导出 ----

    fun importSgf(uri: Uri) {
        val a = getApplication<Application>()
        viewModelScope.launch(Dispatchers.IO) {
            analysisMutex.withLock {
                val text = try {
                    a.contentResolver.openInputStream(uri)?.use { ins ->
                        ins.reader(Charsets.UTF_8).readText()
                    }
                } catch (e: Exception) {
                    null
                }
                if (text.isNullOrBlank()) {
                    _analysis.update { it.copy(status = "读取 SGF 失败") }
                    return@withLock
                }
                val parsed = try {
                    GameTree.fromSgf(text)
                } catch (e: Exception) {
                    null
                }
                if (parsed == null) {
                    _analysis.update { it.copy(status = "SGF 解析失败") }
                    return@withLock
                }
                synchronized(treeLock) { tree = parsed }
                syncedNodeId = -1
                runCatching {
                    val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
                    File(sgfsDir(), "import-$stamp.sgf").writeText(text)
                    refreshSgfs()
                }
                val f = facade
                if (analysisActive && f != null && engineAlive(f.state)) {
                    stopActiveLocked(f)
                    publishTreeLocked()
                    if (syncEngineToNodeLocked(f, currentTreeId())) startAnalyzeAtCurrentLocked(f)
                } else {
                    publishTreeLocked()
                }
                _analysis.update { it.copy(status = "已导入 SGF（${parsed.nodeCount() - 1} 手）") }
            }
        }
    }

    fun exportSgf(uri: Uri, includeAnalysis: Boolean) {
        val a = getApplication<Application>()
        viewModelScope.launch(Dispatchers.IO) {
            analysisMutex.withLock {
                val text = synchronized(treeLock) {
                    tree.toSgf(includeAnalysis = includeAnalysis, komi = 7.5, app = "GoNPU:${BuildConfig.VERSION_NAME}")
                }
                try {
                    val out = a.contentResolver.openOutputStream(uri, "wt")
                        ?: throw IllegalStateException("无法打开输出")
                    out.use { it.write(text.toByteArray(Charsets.UTF_8)) }
                    _analysis.update {
                        it.copy(status = if (includeAnalysis) "已导出带分析 SGF（含 LZ/WV/DM 与注释）" else "已导出 SGF")
                    }
                } catch (e: Exception) {
                    _analysis.update { it.copy(status = "导出 SGF 失败：${e.message}") }
                }
            }
        }
    }

    /** 对弈页导出当前棋局 SGF（不含分析）。 */
    fun exportGameSgf(uri: Uri) {
        val a = getApplication<Application>()
        viewModelScope.launch(Dispatchers.IO) {
            gameMutex.withLock {
                val t = GameTree()
                for (m in goGame.moves) t.playAt(m.vertex, m.color)
                val text = t.toSgf(
                    includeAnalysis = false,
                    komi = gameKomi,
                    app = "GoNPU:${BuildConfig.VERSION_NAME}",
                    date = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date()),
                    rules = gameRules,
                )
                try {
                    a.contentResolver.openOutputStream(uri, "wt")?.use { it.write(text.toByteArray(Charsets.UTF_8)) }
                        ?: throw IllegalStateException("无法打开输出")
                    publishLocked(status = "已导出对局 SGF")
                } catch (e: Exception) {
                    publishLocked(status = "导出 SGF 失败：${e.message}")
                }
            }
        }
    }

    // ------------------------------------------------------------ 棋谱库（本地 SGF）

    private fun sgfsDir(): File = File(getApplication<Application>().filesDir, "sgfs").apply { mkdirs() }

    private fun sgfTextFromGame(result: String?): String {
        val t = GameTree()
        for (m in goGame.moves) t.playAt(m.vertex, m.color)
        return t.toSgf(
            includeAnalysis = false,
            komi = gameKomi,
            app = "GoNPU:${BuildConfig.VERSION_NAME}",
            result = result,
            date = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date()),
            rules = gameRules,
        )
    }

    private fun saveGameToLibraryLocked(resultRe: String?) {
        if (goGame.moveCount <= 0) return
        try {
            val dir = sgfsDir()
            val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
            File(dir, "game-$stamp.sgf").writeText(sgfTextFromGame(resultRe))
            File(dir, "_draft.sgf").delete()
            lastDraftMoves = -1
            refreshSgfs()
        } catch (_: Exception) {
        }
    }

    /** 每次落子后在后台写草稿（异常退出后可在「棋谱」页找到未完成对局）。 */
    private fun saveDraftIfNeededLocked() {
        if (!gameStarted || goGame.moveCount <= 0 || _game.value.result != null) return
        if (lastDraftMoves == goGame.moveCount) return
        lastDraftMoves = goGame.moveCount
        try {
            File(sgfsDir(), "_draft.sgf").writeText(sgfTextFromGame(null))
            refreshSgfs()
        } catch (_: Exception) {
        }
    }

    fun refreshSgfs() {
        val dir = sgfsDir()
        val files = dir.listFiles { f -> f.isFile && f.name.endsWith(".sgf") } ?: emptyArray()
        val out = files.map { f ->
            val text = runCatching { f.readText() }.getOrDefault("")
            val moves = Regex(";[BW]\\[").findAll(text).count()
            fun prop(k: String): String = Regex("$k\\[((?:\\\\.|[^\\]])*)\\]")
                .find(text)?.groupValues?.get(1)?.replace("\\]", "]") ?: ""
            val date = prop("DT").ifBlank {
                SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date(f.lastModified()))
            }
            val result = prop("RE")
            val isDraft = f.name == "_draft.sgf"
            val label = when {
                isDraft -> "未完成对局（草稿）"
                f.name.startsWith("game-") -> "对局"
                f.name.startsWith("import-") -> "导入棋谱"
                else -> f.name.removeSuffix(".sgf")
            }
            SgfEntry(
                file = f,
                name = label,
                moves = moves,
                date = date,
                result = result,
                isDraft = isDraft,
            )
        }.sortedWith(compareByDescending<SgfEntry> { it.isDraft }.thenByDescending { it.file.lastModified() })
        _sgfs.value = out
    }

    /** 从棋谱库打开 SGF 到分析页（在 [onDone] 回调里切换页签）。 */
    fun openSgfFile(file: File, onDone: () -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            val text = runCatching { file.readText() }.getOrNull()
            if (text.isNullOrBlank()) return@launch
            analysisMutex.withLock {
                val parsed = runCatching { GameTree.fromSgf(text) }.getOrNull() ?: return@withLock
                synchronized(treeLock) { tree = parsed }
                syncedNodeId = -1
                analysisSyncedOnce = false
                publishTreeLocked(status = "已打开棋谱（${parsed.nodeCount() - 1} 手）")
            }
            withContext(Dispatchers.Main) { onDone() }
        }
    }

    fun deleteSgfFile(file: File) {
        runCatching { file.delete() }
        refreshSgfs()
    }

    // ------------------------------------------------------------ 模型管理 / HumanSL

    fun refreshModels() {
        val a = getApplication<Application>()
        val dirs = listOfNotNull(
            File(a.filesDir, "models"),
            a.getExternalFilesDir(null)?.let { File(it, "models") },
        )
        val cur = _ui.value.modelPath
        val defaultPath = prefs.getString(PREF_DEFAULT_MODEL, null)
        val out = mutableListOf<ModelEntry>()
        for (dir in dirs) {
            val files = dir.listFiles()?.filter { it.isFile } ?: continue
            val bases = files.filter { it.name.endsWith(".bin.gz") }
                .map { it.name.removeSuffix(".bin.gz") }
                .distinct()
            for (base in bases) {
                val stub = File(dir, "$base.bin.gz")
                val dlc = File(dir, "$base.dlc")
                val tfl = File(dir, "$base.tflite")
                val pkgFiles = listOfNotNull(stub, dlc.takeIf { it.isFile }, tfl.takeIf { it.isFile })
                val total = pkgFiles.sumOf { it.length() }
                when (val r = ModelValidator.validate(pkgFiles)) {
                    is ValidationResult.Valid -> {
                        val p = r.pkg
                        val summary = buildString {
                            append("后端=${p.backend} · ")
                            append(if (p.weightKind == WeightKind.STUB) "存根" else "真权重")
                            append(" · ").append(if (p.runnable) "可运行" else "不可运行")
                            if (p.requiresHumanProfile) append(" · 需人味段位")
                            if (p.requiresForceMaxNNSize) append(" · 需大棋盘")
                            append(" · ").append(formatBytes(total))
                        }
                        out.add(
                            ModelEntry(
                                baseName = base,
                                stubPath = stub.absolutePath,
                                summary = summary,
                                runnable = p.runnable,
                                isCurrent = stub.absolutePath == cur || stub.path == cur,
                                requiresHumanProfile = p.requiresHumanProfile,
                                requiresForceMaxNNSize = p.requiresForceMaxNNSize,
                                backend = p.backend.name,
                                totalBytes = total,
                                isDefault = stub.absolutePath == defaultPath,
                                hasTuned = tunedSummaryOf(base) != null,
                                tunedSummary = tunedSummaryOf(base).orEmpty(),
                            ),
                        )
                    }
                    is ValidationResult.Invalid -> {
                        out.add(
                            ModelEntry(
                                baseName = base,
                                stubPath = stub.absolutePath,
                                summary = "无效：${r.message}",
                                runnable = false,
                                isCurrent = stub.absolutePath == cur,
                                requiresHumanProfile = false,
                                requiresForceMaxNNSize = false,
                                backend = "-",
                                totalBytes = total,
                                isDefault = stub.absolutePath == defaultPath,
                                hasTuned = tunedSummaryOf(base) != null,
                                tunedSummary = tunedSummaryOf(base).orEmpty(),
                            ),
                        )
                    }
                }
            }
        }
        _models.value = out.sortedBy { it.baseName.lowercase() }
    }

    /** 设为默认模型（持久化；下次启动/切回 App 自动选中，启动引擎使用它）。 */
    fun setDefaultModel(stubPath: String) {
        val model = File(stubPath)
        if (!model.isFile) {
            _ui.update { it.copy(storageHint = "模型文件不存在：$stubPath") }
            refreshModels()
            return
        }
        prefs.edit().putString(PREF_DEFAULT_MODEL, model.absolutePath).apply()
        _ui.update {
            it.copy(
                modelPath = model.absolutePath,
                storageHint = "已设为默认模型（启动引擎时使用）；若引擎正在运行，请重新启动引擎生效",
            )
        }
        refreshModelSummary()
        refreshModels()
    }

    // ---- 模型调优（genconfig）----

    private fun tunedCfgFile(baseName: String): File {
        val safe = baseName.replace(Regex("[^A-Za-z0-9._-]"), "_").take(120).ifEmpty { "model" }
        return File(File(getApplication<Application>().filesDir, "tuned"), "$safe.cfg")
    }

    private fun readTunedCfg(baseName: String): String? {
        val f = tunedCfgFile(baseName)
        if (!f.isFile) return null
        return runCatching { f.readText() }.getOrNull()
    }

    /** 供模型页「查看」弹窗读取调优 cfg 文本。 */
    fun tunedCfgText(baseName: String): String? = readTunedCfg(baseName)

    private fun tunedSummaryOf(baseName: String): String? {
        val text = readTunedCfg(baseName) ?: return null
        fun value(key: String): String? = text.lineSequence()
            .map { it.trim() }
            .firstOrNull { l ->
                !l.startsWith("#") && l.startsWith(key) &&
                    l.substring(key.length).trimStart().startsWith("=")
            }
            ?.substringAfter("=")
            ?.substringBefore("#")
            ?.trim()
        val threads = value("numSearchThreads")
        val cache = value("nnCacheSizePowerOfTwo")
        val sb = StringBuilder()
        if (threads != null) sb.append("线程 $threads")
        if (cache != null) {
            if (sb.isNotEmpty()) sb.append(" · ")
            sb.append("缓存 2^$cache")
        }
        if (sb.isEmpty()) sb.append("已生成 cfg")
        return "已调优：$sb"
    }

    /**
     * 调用引擎自带 `genconfig` 为指定模型生成调优 cfg（每模型一份，保存在 files/tuned/<模型>.cfg）。
     * 调优期间不能运行引擎（同一时间只能有一个进程使用 NPU）。
     */
    fun tuneModel(baseName: String, stubPath: String) {
        if (_ui.value.tuningRunning || tuneRunning) return
        val a = getApplication<Application>()
        val stub = File(stubPath)
        if (!stub.isFile) {
            _ui.update { it.copy(tuningMessage = "模型文件不存在：$stubPath") }
            return
        }
        val f = facade
        if (f != null && engineAlive(f.state)) {
            _ui.update { it.copy(tuningMessage = "调优需要独占 NPU：请先停止引擎后再试") }
            return
        }
        tuneRunning = true
        tuneCancel = false
        val modelDir = stub.parentFile ?: File(a.filesDir, "models")
        val nativeLib = a.applicationInfo.nativeLibraryDir
        val out = tunedCfgFile(baseName)
        val logBuf = StringBuilder()
        var lastUi = 0L
        _ui.update {
            it.copy(
                tuningRunning = true,
                tuningModel = baseName,
                tuningMessage = "正在启动 genconfig…",
                tuningLog = "",
            )
        }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                normalizeRuntimeLayout()
                stageHexagonForModel(modelDir)
                val env = buildEngineEnv(modelDir)
                val res = GenConfigRunner.run(
                    GenConfigRequest(
                        enginePath = File(nativeLib, "libkatago.so").absolutePath,
                        modelPath = stub.absolutePath,
                        outputPath = out.absolutePath,
                        workDir = modelDir.absolutePath,
                        env = env,
                        tuningVisits = 30,
                        timeoutMs = 900_000L,
                    ),
                    onLog = { line ->
                        synchronized(logBuf) {
                            if (logBuf.isNotEmpty()) logBuf.append('\n')
                            logBuf.append(line)
                            if (logBuf.length > 12_000) logBuf.delete(0, logBuf.length - 12_000)
                        }
                        val now = SystemClock.elapsedRealtime()
                        if (now - lastUi > 300L) {
                            lastUi = now
                            val tail = synchronized(logBuf) { logBuf.toString() }
                            _ui.update { it.copy(tuningLog = tail) }
                        }
                    },
                    isCancelled = { tuneCancel },
                )
                val finalLog = synchronized(logBuf) { logBuf.toString() }
                when (res) {
                    is GenConfigResult.Success -> {
                        val summary = tunedSummaryOf(baseName) ?: "已生成 cfg"
                        _ui.update {
                            it.copy(
                                tuningRunning = false,
                                tuningLog = finalLog,
                                tuningMessage = "调优完成：$summary（下次启动该模型生效）",
                            )
                        }
                        refreshModels()
                    }
                    is GenConfigResult.Failed -> {
                        _ui.update {
                            it.copy(
                                tuningRunning = false,
                                tuningLog = finalLog,
                                tuningMessage = "调优失败：${res.message}",
                            )
                        }
                    }
                }
            } catch (e: Exception) {
                _ui.update {
                    it.copy(tuningRunning = false, tuningMessage = "调优异常：${e.message}")
                }
            } finally {
                tuneRunning = false
                tuneCancel = false
            }
        }
    }

    fun cancelTune() {
        tuneCancel = true
    }

    fun clearTunedCfg(baseName: String) {
        val f = tunedCfgFile(baseName)
        if (f.isFile) f.delete()
        _ui.update { it.copy(tuningMessage = "已清除 $baseName 的调优结果（下次启动使用默认配置）") }
        refreshModels()
    }

    fun selectModel(stubPath: String) {
        val model = File(stubPath)
        if (!model.isFile) {
            _ui.update { it.copy(storageHint = "模型文件不存在：$stubPath") }
            refreshModels()
            return
        }
        _ui.update {
            it.copy(
                modelPath = model.absolutePath,
                storageHint = "已设为当前模型；若引擎正在运行，请重新启动引擎使其生效",
            )
        }
        refreshModelSummary()
        refreshModels()
    }

    fun deleteModel(baseName: String, stubPath: String) {
        val a = getApplication<Application>()
        val stub = File(stubPath)
        val dir = stub.parentFile ?: File(a.filesDir, "models")
        for (ext in listOf(".bin.gz", ".dlc", ".tflite", ".dlc.cache")) {
            val f = File(dir, baseName + ext)
            if (f.isFile) runCatching { f.delete() }
        }
        val tunedDeleted = runCatching { tunedCfgFile(baseName).delete() }.getOrDefault(false)
        if (prefs.getString(PREF_DEFAULT_MODEL, null) == stubPath) {
            prefs.edit().remove(PREF_DEFAULT_MODEL).apply()
        }
        val wasCurrent = _ui.value.modelPath == stub.absolutePath
        if (wasCurrent) {
            _ui.update { it.copy(modelPath = "") }
            autoDetectModel()
        }
        _ui.update {
            it.copy(
                storageHint = "已删除模型 $baseName" +
                    (if (tunedDeleted) "（含调优 cfg）" else "") +
                    (if (wasCurrent) "；已切换到自动发现的模型" else ""),
            )
        }
        refreshModels()
        refreshModelSummary()
    }

    fun refreshHumanProfiles() {
        refreshModels()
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
                refreshModels()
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
        val st = _settings.value
        val key = "$fast|${st.threads}|${st.nnCachePow}|${st.pondering}|${st.pvLength}|${st.firstLoadTimeoutSec}"
        val existing = facade
        if (existing != null && facadeKey == key) return existing
        existing?.shutdown()

        val timeouts = if (fast) {
            Timeouts(initialLoadMs = 15_000L, commandMs = 3_000L, quitMs = 800L, stallMs = 2_000L)
        } else {
            Timeouts(initialLoadMs = st.firstLoadTimeoutSec * 1000L)
        }
        val f = EngineFacade(RealEndpointFactory(), timeouts)
        f.onState = { st ->
            if (st is EngineState.Launching && st.attempt > 1) {
                warmStartAtMs = SystemClock.elapsedRealtime()
            }
            if (st is EngineState.Failed || st is EngineState.Stopped) {
                needsResync = true
                analysisSyncedOnce = false
                syncedNodeId = -1
                analysisTargetNodeId = -1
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
            val alive = st is EngineState.Ready || st is EngineState.Analyzing || st is EngineState.Searching
            _ui.update {
                it.copy(
                    state = st,
                    pid = f.pid,
                    failureHint = hint,
                    // 引擎不在运行/正在加载时清掉实时分析快照，避免残留胜率/候选/visits 与"分析中"
                    analyze = if (alive) it.analyze else null,
                    analyzeFrames = if (alive) it.analyzeFrames else 0,
                    visitsPerSec = if (alive) it.visitsPerSec else null,
                )
            }
            if (!alive) {
                lastAnalyzeVisits = -1
                lastAnalyzeAtMs = 0L
                smoothedSpeed = 0f
            }
            // 同步分析页/对弈页的状态文案（未启动/加载中/已停止/失败时不再显示"分析中"）
            when (st) {
                is EngineState.Launching, is EngineState.Warming -> _analysis.update {
                    if (analysisActive) it.copy(status = "引擎启动中…") else it
                }
                is EngineState.Failed -> {
                    _analysis.update {
                        if (analysisActive) it.copy(status = "引擎启动失败：${st.kind}") else it
                    }
                    _game.update {
                        if (it.aiThinking) it.copy(aiThinking = false, status = "引擎异常，请重新启动引擎") else it
                    }
                }
                is EngineState.Stopped -> {
                    _analysis.update {
                        if (analysisActive) it.copy(status = "引擎已停止") else it
                    }
                    _game.update {
                        if (it.aiThinking) it.copy(aiThinking = false, status = "引擎已停止") else it
                    }
                }
                else -> {}
            }
            refreshLogs()
            if (st is EngineState.Ready && needsResync) {
                needsResync = false
                viewModelScope.launch(Dispatchers.IO) { resyncAfterRecovery() }
            }
        }
        f.onStderr = { refreshLogs() }
        f.onAnalyze = { snap ->
            // 分析页签下：只接受属于当前节点的帧；对弈页签（搜索/分析）照旧刷新
            val stale = analysisActive && analysisTargetNodeId >= 0 && analysisTargetNodeId != currentTreeId()
            if (!stale) {
                val speed = computeAnalyzeSpeed(snap)
                _ui.update {
                    it.copy(
                        analyze = snap,
                        analyzeFrames = it.analyzeFrames + 1,
                        visitsPerSec = speed,
                    )
                }
                if (analysisActive) recordAnalysisSnapshot(snap)
            }
        }
        f.onAnalyzeEnd = { end ->
            _ui.update { it.copy(lastAnalyzeEnd = describeEnd(end), visitsPerSec = 0) }
            refreshLogs()
        }
        facade = f
        facadeKey = key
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

    /** 引擎（gtp / genconfig）共用的子进程环境：运行库搜索路径 + hexagon 目录。 */
    private fun buildEngineEnv(modelDir: File): Map<String, String> {
        val app = getApplication<Application>()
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
        return env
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

        val baseName = model.name.removeSuffix(".bin.gz")
        val tunedText = readTunedCfg(baseName)
        val st = _settings.value
        ConfigWriter.write(
            EngineSettings(
                logDir = logDir.absolutePath,
                threads = st.threads,
                pondering = st.pondering,
                nnCacheSizePowerOfTwo = st.nnCachePow,
                rules = st.rules,
                komi = st.komi,
                analysisPVLen = st.pvLength,
                forceMaxNNSize = ui.forceMaxNn,
                humanProfile = ui.humanProfile.trim().ifEmpty { null },
            ),
            cfg,
            tunedCfg = tunedText,
        )

        val nativeLib = app.applicationInfo.nativeLibraryDir
        val env = buildEngineEnv(modelDir)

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
        val minRank = when (_settings.value.logLevel) {
            "ALL" -> 0
            "INFO" -> 1
            "WARN" -> 2
            else -> 3
        }
        fun rank(l: LogLevel): Int = when (l) {
            LogLevel.INFO -> 1
            LogLevel.WARN -> 2
            LogLevel.ERROR -> 3
        }
        val lines = f.logs.filter { rank(it.level) >= minRank }.takeLast(200).map { e ->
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
                _ui.update { it.copy(requiresHumanProfile = p.requiresHumanProfile) }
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
            is ValidationResult.Invalid -> {
                _ui.update { it.copy(requiresHumanProfile = false) }
                "校验失败：${r.message}"
            }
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
        val tunedInfo = run {
            val b = File(ui.modelPath).name.removeSuffix(".bin.gz")
            tunedSummaryOf(b) ?: "无（使用默认性能配置）"
        }
        sb.appendLine("模型调优(genconfig): $tunedInfo")
        prefs.getString(PREF_DEFAULT_MODEL, null)?.let { sb.appendLine("默认模型: $it") }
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
