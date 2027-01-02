package com.gonpu.app

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.gonpu.engine.EngineState
import com.gonpu.engine.analyze.AnalyzeSnapshot
import java.util.Locale
import kotlin.math.roundToInt

// 配色对齐 zhizi-web DESIGN：深夜蓝黑背景 + 深海蓝面板 + 琥珀金强调
private val BgDeep = Color(0xFF0F0F23)
private val BgPanel = Color(0xFF16213E)
private val Accent = Color(0xFFE8B931)
private val TextMain = Color(0xFFE0E0E0)
private val TextMuted = Color(0xFF8B8FA3)
private val WinBlack = Color(0xFF4A9EFF)

private val SHEET_TABS = listOf(
    "info" to "棋局分析",
    "tree" to "落子树",
    "winrate" to "胜率图",
    "variation" to "变化图",
    "hawk" to "鹰眼分析",
)

/**
 * 分析主页（zhizi-web 手机端布局）：
 *  顶部紧凑栏（引擎状态 + 分析启停 + 对弈入口）
 *  → 棋盘（自适应居中）
 *  → 可收起底部面板：Tab 栏 [棋局分析 / 落子树 / 胜率图 / 变化图 / 鹰眼分析]
 *  → 底栏工具条：新建 / 菜单 / 更多 / 自动 ... 上一手 / 手数 / 下一手
 * 胜率图放在底部面板的「胜率图」tab；默认展开该 tab。
 */
@Composable
fun AnalysisScreen(vm: DebugViewModel, onOpenGame: () -> Unit) {
    val ui by vm.ui.collectAsState()
    val a by vm.analysis.collectAsState()
    var sheetOpen by remember { mutableStateOf(true) }
    var activeTab by remember { mutableStateOf("winrate") }
    var moreOpen by remember { mutableStateOf(false) }
    var exportAnalyzed by remember { mutableStateOf(false) }

    val engineAlive = ui.state is EngineState.Ready ||
        ui.state is EngineState.Analyzing ||
        ui.state is EngineState.Searching

    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri -> if (uri != null) vm.importSgf(uri) }

    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/x-go-sgf"),
    ) { uri -> if (uri != null) vm.exportSgf(uri, exportAnalyzed) }

    fun doExport(analyzed: Boolean) {
        exportAnalyzed = analyzed
        val suffix = if (analyzed) "-kata" else ""
        exportLauncher.launch("gonpu-analysis-${System.currentTimeMillis() / 1000}$suffix.sgf")
    }

    LaunchedEffect(Unit) { vm.onAnalysisTabEnter() }
    LaunchedEffect(ui.state) {
        if (ui.state is EngineState.Ready) vm.onAnalysisEngineReady()
    }

    Column(Modifier.fillMaxSize().background(BgDeep)) {
        // ---- 顶部紧凑栏 ----
        AnalysisTopBar(
            ui = ui,
            analyzeOn = a.analyzeOn,
            alive = engineAlive,
            busy = ui.busy,
            onStart = vm::start,
            onToggleAnalyze = vm::analysisToggleAnalyze,
            onOpenGame = onOpenGame,
        )

        // ---- 棋盘区域（自适应正方形居中） ----
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            contentAlignment = Alignment.Center,
        ) {
            val side = if (maxWidth < maxHeight) maxWidth else maxHeight
            GameBoard(
                cells = a.cells,
                lastX = a.lastX,
                lastY = a.lastY,
                toMove = a.toMove,
                showOwnership = a.showOwnership,
                showCandidates = a.showCandidates,
                analyze = ui.analyze,
                modifier = Modifier.size(side),
                onTap = vm::onAnalysisTap,
            )
        }

        // ---- 棋盘下方小状态行（类似 zhizi 的 player badges） ----
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 2.dp),
        ) {
            Text(
                "第 ${a.moveNumber} 手 · 轮${if (a.toMove == 1) "黑" else "白"}",
                fontSize = 11.sp,
                color = TextMain,
                fontFamily = FontFamily.Monospace,
            )
            Spacer(Modifier.weight(1f))
            Text(
                a.status.ifEmpty { if (a.analyzeOn) "分析中…" else "分析已关闭" },
                fontSize = 10.sp,
                color = TextMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = 8.dp),
            )
        }

        // ---- 底部面板（Tab 栏 + 内容，可收起） ----
        if (sheetOpen) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .height(226.dp)
                    .clip(RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp))
                    .background(BgPanel.copy(alpha = 0.96f)),
            ) {
                // Tab 栏（可横向滚动）
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth().height(38.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .weight(1f)
                            .horizontalScroll(rememberScrollState()),
                    ) {
                        for ((id, label) in SHEET_TABS) {
                            val selected = activeTab == id
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                modifier = Modifier
                                    .clickable { activeTab = id }
                                    .padding(horizontal = 10.dp, vertical = 4.dp),
                            ) {
                                Text(
                                    label,
                                    fontSize = 12.sp,
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                                    color = if (selected) Accent else TextMuted,
                                    maxLines = 1,
                                )
                                Spacer(Modifier.height(3.dp))
                                Box(
                                    Modifier
                                        .width(26.dp)
                                        .height(2.dp)
                                        .background(if (selected) Accent else Color.Transparent),
                                )
                            }
                        }
                    }
                    Text(
                        "▼",
                        fontSize = 14.sp,
                        color = TextMuted,
                        modifier = Modifier
                            .clickable { sheetOpen = false }
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                    )
                }
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(1.dp)
                        .background(Color(0xFF2A3A5C).copy(alpha = 0.3f)),
                )
                // Tab 内容
                Box(Modifier.fillMaxSize().padding(horizontal = 10.dp, vertical = 6.dp)) {
                    when (activeTab) {
                        "info" -> InfoTab(
                            ui = ui,
                            a = a,
                            onImportSgf = { importLauncher.launch(arrayOf("*/*")) },
                            onExportSgf = { doExport(false) },
                            onExportAnalyzed = { doExport(true) },
                            vm = vm,
                        )
                        "tree" -> TreeTab(a, vm)
                        "winrate" -> WinrateTab(a, ui.analyze, vm)
                        "variation" -> VariationTab(ui.analyze, vm)
                        else -> HawkTab()
                    }
                }
            }
        }

        // ---- 底栏工具条 ----
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
                .background(Color(0xFF0F0F23))
                .border(0.5.dp, Color(0xFF2A3A5C).copy(alpha = 0.4f))
                .padding(horizontal = 2.dp),
        ) {
            BottomIcon("＋", enabled = true, desc = "新建棋谱") { vm.analysisClear() }
            BottomIcon("▤", enabled = true, active = sheetOpen, desc = "展开/收起面板") {
                sheetOpen = !sheetOpen
            }
            Box {
                BottomIcon("⋯", enabled = true, desc = "更多") { moreOpen = true }
                DropdownMenu(expanded = moreOpen, onDismissRequest = { moreOpen = false }) {
                    DropdownMenuItem(
                        text = { Text("后退 5 步", fontSize = 12.sp) },
                        onClick = { moreOpen = false; vm.analysisBack5() },
                    )
                    DropdownMenuItem(
                        text = { Text("前进 5 步", fontSize = 12.sp) },
                        onClick = { moreOpen = false; vm.analysisForward5() },
                    )
                    DropdownMenuItem(
                        text = { Text("第一手", fontSize = 12.sp) },
                        onClick = { moreOpen = false; vm.analysisFirst() },
                    )
                    DropdownMenuItem(
                        text = { Text("最后一手", fontSize = 12.sp) },
                        onClick = { moreOpen = false; vm.analysisLast() },
                    )
                    DropdownMenuItem(
                        text = { Text("删除当前分支", fontSize = 12.sp) },
                        onClick = { moreOpen = false; vm.analysisDeleteBranch() },
                    )
                    DropdownMenuItem(
                        text = { Text(if (a.showCandidates) "候选点: 开 ✓" else "候选点: 关", fontSize = 12.sp) },
                        onClick = { vm.analysisToggleCandidates(); moreOpen = false },
                    )
                    DropdownMenuItem(
                        text = { Text(if (a.showOwnership) "形势判断: 开 ✓" else "形势判断: 关", fontSize = 12.sp) },
                        onClick = { vm.analysisToggleOwnership(); moreOpen = false },
                    )
                    DropdownMenuItem(
                        text = { Text("导入 SGF…", fontSize = 12.sp) },
                        onClick = { moreOpen = false; importLauncher.launch(arrayOf("*/*")) },
                    )
                    DropdownMenuItem(
                        text = { Text("保存 SGF 到本地", fontSize = 12.sp) },
                        onClick = { moreOpen = false; doExport(false) },
                    )
                    DropdownMenuItem(
                        text = { Text("保存带分析 SGF（LizzieYzy 兼容）", fontSize = 12.sp) },
                        onClick = { moreOpen = false; doExport(true) },
                    )
                }
            }
            // 自动分析（当前节点已有分析结果才前进）
            if (a.analyzeOn && engineAlive) {
                val autoOn = a.autoAnalyze
                Text(
                    "自动",
                    fontSize = 11.sp,
                    fontWeight = if (autoOn) FontWeight.Bold else FontWeight.Normal,
                    color = if (autoOn) Accent else TextMuted,
                    modifier = Modifier
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (autoOn) Accent.copy(alpha = 0.12f) else Color.Transparent)
                        .border(0.5.dp, if (autoOn) Accent.copy(alpha = 0.45f) else Color.Transparent, RoundedCornerShape(12.dp))
                        .clickable { vm.toggleAutoAnalyze() }
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                )
            }
            Spacer(Modifier.weight(1f))
            BottomIcon("◀", enabled = a.canPrev, desc = "上一步") { vm.analysisPrev() }
            Text(
                "${a.moveNumber}",
                fontSize = 11.sp,
                color = TextMuted,
                fontFamily = FontFamily.Monospace,
                modifier = Modifier.width(30.dp),
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            )
            BottomIcon("▶", enabled = a.canNext, desc = "下一步") { vm.analysisNext() }
        }
    }
}

@Composable
private fun BottomIcon(
    symbol: String,
    enabled: Boolean,
    desc: String,
    active: Boolean = false,
    onClick: () -> Unit,
) {
    val color = when {
        !enabled -> TextMuted.copy(alpha = 0.35f)
        active -> Accent
        else -> TextMuted
    }
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(40.dp)
            .clip(RoundedCornerShape(8.dp))
            .clickable(enabled = enabled) { onClick() },
    ) {
        Text(symbol, fontSize = 17.sp, color = color)
    }
}

@Composable
private fun AnalysisTopBar(
    ui: DebugUiState,
    analyzeOn: Boolean,
    alive: Boolean,
    busy: Boolean,
    onStart: () -> Unit,
    onToggleAnalyze: () -> Unit,
    onOpenGame: () -> Unit,
) {
    val st = ui.state
    val engineLabel = when (st) {
        is EngineState.Ready -> "引擎就绪 ${"%.1f".format(Locale.US, st.loadMs / 1000.0)}s"
        is EngineState.Analyzing -> "分析中"
        is EngineState.Searching -> "AI 思考中"
        is EngineState.Launching, is EngineState.Warming -> "加载中 ${ui.elapsedSec}s"
        is EngineState.Failed -> "引擎失败: ${st.kind}"
        EngineState.Unconfigured -> "引擎未启动"
        EngineState.Stopped -> "引擎已停止"
    }
    val dotColor = when {
        alive -> Color(0xFF4CAF50)
        st is EngineState.Failed -> Color(0xFFEF5350)
        else -> TextMuted
    }
    Column(
        Modifier
            .fillMaxWidth()
            .background(Color(0xFF0F0F23))
            .padding(horizontal = 8.dp, vertical = 4.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(7.dp).clip(RoundedCornerShape(4.dp)).background(dotColor))
                    Spacer(Modifier.width(5.dp))
                    Text("AI 分析", fontSize = 14.sp, fontWeight = FontWeight.Bold, color = TextMain)
                }
                Text(engineLabel, fontSize = 10.sp, color = TextMuted)
            }
            if (!alive && !busy) {
                Button(
                    onClick = onStart,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                ) { Text("启动引擎", fontSize = 12.sp) }
                Spacer(Modifier.width(6.dp))
            } else if (alive) {
                val on = analyzeOn
                OutlinedButton(
                    onClick = onToggleAnalyze,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                    border = androidx.compose.foundation.BorderStroke(1.dp, if (on) Color(0xFFEF5350).copy(alpha = 0.5f) else WinBlack.copy(alpha = 0.5f)),
                ) {
                    Text(
                        if (on) "停止分析" else "开始分析",
                        fontSize = 12.sp,
                        color = if (on) Color(0xFFFF6B6B) else WinBlack,
                    )
                }
                Spacer(Modifier.width(6.dp))
            }
            OutlinedButton(
                onClick = onOpenGame,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
            ) { Text("对弈 →", fontSize = 12.sp) }
        }
        if (!alive && st !is EngineState.Launching && st !is EngineState.Warming) {
            Text(
                ui.modelSummary.ifEmpty { "未选择模型" } + " · 首次使用到「模型」页导入模型、「调试」页导入运行库",
                fontSize = 10.sp,
                color = TextMuted,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

// ------------------------------------------------------------ Tab 内容

@Composable
private fun InfoTab(
    ui: DebugUiState,
    a: AnalysisUiState,
    onImportSgf: () -> Unit,
    onExportSgf: () -> Unit,
    onExportAnalyzed: () -> Unit,
    vm: DebugViewModel,
) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Text(
            "第 ${a.moveNumber} 手 · 轮${if (a.toMove == 1) "黑" else "白"} · 19 路 · 中国规则 · 贴目 7.5",
            fontSize = 12.sp,
            color = TextMain,
        )
        Spacer(Modifier.height(2.dp))
        Text(
            "模型: ${ui.modelSummary.ifEmpty { "—" }}",
            fontSize = 11.sp,
            color = TextMuted,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(2.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            SheetChip(if (a.autoAlternate) "交替落子: 开" else "交替落子: 关", a.autoAlternate) { vm.analysisToggleAlternate() }
            SheetChip(if (a.brush == 1) "手动黑✓" else "手动黑", a.brush == 1) { vm.analysisSetBrush(1) }
            SheetChip(if (a.brush == 2) "手动白✓" else "手动白", a.brush == 2) { vm.analysisSetBrush(2) }
        }
        Spacer(Modifier.height(4.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            SheetChip(if (a.showCandidates) "候选: 开" else "候选: 关", a.showCandidates) { vm.analysisToggleCandidates() }
            SheetChip(if (a.showOwnership) "形势: 开" else "形势: 关", a.showOwnership) { vm.analysisToggleOwnership() }
        }
        Spacer(Modifier.height(6.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            SheetButton("导入 SGF", onImportSgf)
            SheetButton("导出 SGF", onExportSgf)
            SheetButton("导出带分析 SGF", onExportAnalyzed)
        }
    }
}

@Composable
private fun SheetChip(label: String, active: Boolean, onClick: () -> Unit) {
    Text(
        label,
        fontSize = 11.sp,
        color = if (active) Accent else TextMuted,
        maxLines = 1,
        modifier = Modifier
            .clip(RoundedCornerShape(12.dp))
            .background(if (active) Accent.copy(alpha = 0.12f) else Color(0xFF1A1A2E))
            .border(0.5.dp, if (active) Accent.copy(alpha = 0.45f) else Color(0xFF2A3A5C).copy(alpha = 0.5f), RoundedCornerShape(12.dp))
            .clickable { onClick() }
            .padding(horizontal = 8.dp, vertical = 4.dp),
    )
}

@Composable
private fun SheetButton(label: String, onClick: () -> Unit) {
    OutlinedButton(
        onClick = onClick,
        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
    ) { Text(label, fontSize = 11.sp, maxLines = 1) }
}

/** 落子树：整棵树按深度缩进列出（当前路径高亮，分支标记，点击跳转，当前分支可删）。 */
@Composable
private fun TreeTab(a: AnalysisUiState, vm: DebugViewModel) {
    if (a.treeRows.isEmpty()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("尚未落子。点棋盘空点落子开始分析。", fontSize = 12.sp, color = TextMuted)
        }
        return
    }
    LazyColumn(Modifier.fillMaxSize()) {
        items(a.treeRows, key = { it.id }) { row ->
            val indent = ((row.depth - 1).coerceIn(0, 8)) * 12
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = indent.dp, bottom = 1.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(if (row.isCurrent) Accent.copy(alpha = 0.14f) else Color.Transparent)
                    .clickable { vm.analysisGotoNode(row.id) }
                    .padding(horizontal = 4.dp, vertical = 3.dp),
            ) {
                Text(
                    "${row.depth}.",
                    fontSize = 10.sp,
                    color = TextMuted,
                    fontFamily = FontFamily.Monospace,
                    modifier = Modifier.width(24.dp),
                )
                Text(
                    (if (row.color == com.gonpu.engine.game.Stone.BLACK) "黑 " else "白 ") + row.vertex,
                    fontSize = 12.sp,
                    color = if (row.isCurrent) Accent else TextMain,
                    fontWeight = if (row.isCurrent) FontWeight.Bold else FontWeight.Normal,
                )
                if (row.hasBranch) {
                    Text(" 分支", fontSize = 9.sp, color = Accent)
                }
                Spacer(Modifier.weight(1f))
                Text(
                    row.blackWinrate?.let { "黑 ${pct(it)}" } ?: "—",
                    fontSize = 10.sp,
                    color = if (row.blackWinrate != null) TextMain else TextMuted,
                    fontFamily = FontFamily.Monospace,
                )
                if (row.isCurrent && row.depth > 0) {
                    TextButton(
                        onClick = { vm.analysisDeleteBranch() },
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                    ) { Text("删支", fontSize = 10.sp, color = Color(0xFFFF6B6B)) }
                }
            }
        }
    }
}

/** 胜率图：曲线 + 实时胜率条（对应 zhizi 的 winrate tab）。 */
@Composable
private fun WinrateTab(a: AnalysisUiState, analyze: AnalyzeSnapshot?, vm: DebugViewModel) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        WinrateCurve(
            curve = a.curve,
            current = a.curveCurrent,
            onJump = vm::analysisJumpToPly,
            modifier = Modifier
                .fillMaxWidth()
                .height(118.dp),
        )
        Spacer(Modifier.height(6.dp))
        val stmWin = analyze?.rootWinrate
        val blackWin = stmWin?.let { if (a.toMove == 1) it else 1f - it }
        // 黑|白 胜率条（数字在条内，zhizi 风格）
        Row(
            Modifier
                .fillMaxWidth()
                .height(18.dp)
                .clip(RoundedCornerShape(9.dp))
                .background(Color(0xFF2A3A5C).copy(alpha = 0.4f)),
        ) {
            if (blackWin == null) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text("连接 AI 并开始分析", fontSize = 10.sp, color = TextMuted)
                }
            } else {
                Box(
                    Modifier
                        .weight(blackWin.coerceIn(0.05f, 0.95f))
                        .height(18.dp)
                        .background(Color(0xFF1A1A1A)),
                    contentAlignment = Alignment.Center,
                ) { Text("${(blackWin * 100).roundToInt()}%", fontSize = 10.sp, fontWeight = FontWeight.Bold, color = Color.White) }
                Box(
                    Modifier
                        .weight((1f - blackWin).coerceIn(0.05f, 0.95f))
                        .height(18.dp)
                        .background(Color(0xFFE8E8E8)),
                    contentAlignment = Alignment.Center,
                ) { Text("${((1f - blackWin) * 100).roundToInt()}%", fontSize = 10.sp, fontWeight = FontWeight.Bold, color = Color(0xFF1A1A2E)) }
            }
        }
        Spacer(Modifier.height(4.dp))
        val stmLead = analyze?.rootScoreLead
        val blackLead = stmLead?.let { if (a.toMove == 1) it else -it }
        Text(
            "第 ${a.moveNumber} 手 · 黑胜率 " + (blackWin?.let { pct(it) } ?: "—") +
                (blackLead?.let { " · " + (if (it >= 0) "黑领先 " else "白领先 ") + "%.1f 目".format(Locale.US, kotlin.math.abs(it)) } ?: "") +
                (analyze?.rootVisits?.let { " · visits $it" } ?: ""),
            fontSize = 11.sp,
            color = TextMain,
            fontFamily = FontFamily.Monospace,
        )
        Text(
            "点击曲线可跳到对应手数；每个已分析节点的胜率都会记入棋谱（导出带分析 SGF 时一并写入）",
            fontSize = 10.sp,
            color = TextMuted,
        )
    }
}

/** 变化图：当前局面候选点列表，点选候选可在棋盘上落子形成变化。 */
@Composable
private fun VariationTab(analyze: AnalyzeSnapshot?, vm: DebugViewModel) {
    val cands = analyze?.moves.orEmpty().sortedBy { it.order ?: Int.MAX_VALUE }.take(6)
    if (cands.isEmpty()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("等待分析候选点…", fontSize = 12.sp, color = TextMuted)
        }
        return
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Text("点选候选可在当前局面落这一手（形成变化分支）", fontSize = 10.sp, color = TextMuted)
        Spacer(Modifier.height(2.dp))
        cands.forEachIndexed { idx, mv ->
            val wr = mv.winrate?.let { pct(it) } ?: "—"
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(4.dp))
                    .clickable { vm.analysisPlayCandidate(mv.move) }
                    .padding(vertical = 4.dp, horizontal = 2.dp),
            ) {
                Text(
                    "${idx + 1}",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    color = Accent,
                    modifier = Modifier.width(18.dp),
                )
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            mv.move,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            color = TextMain,
                            modifier = Modifier.width(44.dp),
                        )
                        Text(
                            "胜率 $wr · ${mv.visits ?: 0} visits",
                            fontSize = 11.sp,
                            color = TextMuted,
                            fontFamily = FontFamily.Monospace,
                        )
                    }
                    if (mv.pv.isNotEmpty()) {
                        Text(
                            "PV " + mv.pv.take(9).joinToString(" "),
                            fontSize = 10.sp,
                            color = TextMuted,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Text("落子 ›", fontSize = 11.sp, color = WinBlack)
            }
            Box(Modifier.fillMaxWidth().height(0.5.dp).background(Color(0xFF2A3A5C).copy(alpha = 0.25f)))
        }
    }
}

@Composable
private fun HawkTab() {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text("鹰眼分析", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = TextMain)
            Spacer(Modifier.height(4.dp))
            Text(
                "鹰眼分析在 zhizi-web 中是云端服务（需要服务端棋谱库/策略）；\nGoNPU 为本地离线应用，暂未提供。\n可先用「落子树」「胜率图」「变化图」复盘。",
                fontSize = 11.sp,
                color = TextMuted,
                lineHeight = 16.sp,
            )
        }
    }
}

/**
 * 胜率曲线（zhizi-web 风格配色）：横轴手数、纵轴黑方胜率（上=黑优）。
 * [curve] 每个元素为黑方胜率 0..1；-1 表示该手未分析（断线跳过）。
 */
@Composable
private fun WinrateCurve(
    curve: List<Float>,
    current: Int,
    onJump: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val bg = Color(0xFF16213E)
    val midLine = Color(0xFF2A3A5C)
    val line = WinBlack
    val fill = WinBlack.copy(alpha = 0.18f)
    val curColor = Accent

    Box(modifier = modifier.clip(RoundedCornerShape(6.dp)).background(bg)) {
        val valid = curve.withIndex().filter { it.value >= 0f }
        if (valid.isEmpty()) {
            Text(
                "等待分析数据以生成胜率曲线…",
                fontSize = 11.sp,
                color = TextMuted,
                modifier = Modifier.align(Alignment.Center),
            )
        }
        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(curve.size) {
                    detectTapGestures { off ->
                        if (curve.size <= 1) return@detectTapGestures
                        val pad = 8f
                        val w = (size.width - pad * 2).coerceAtLeast(1f)
                        val frac = ((off.x - pad) / w).coerceIn(0f, 1f)
                        val idx = (frac * (curve.size - 1)).roundToInt().coerceIn(0, curve.size - 1)
                        onJump(idx)
                    }
                },
        ) {
            val pad = 8f
            val w = size.width - pad * 2
            val h = size.height
            val topPad = 6f
            val botPad = 6f
            val usableH = (h - topPad - botPad).coerceAtLeast(1f)

            fun xOf(i: Int, total: Int): Float =
                if (total <= 1) pad + w / 2f else pad + w * i / (total - 1)

            fun yOf(v: Float): Float = topPad + (1f - v.coerceIn(0f, 1f)) * usableH

            // 50% 中线 + 25/75 虚线
            drawLine(midLine, Offset(pad, yOf(0.5f)), Offset(pad + w, yOf(0.5f)), strokeWidth = 1.4f)
            val dash = PathEffect.dashPathEffect(floatArrayOf(6f, 6f), 0f)
            drawLine(midLine.copy(alpha = 0.6f), Offset(pad, yOf(0.25f)), Offset(pad + w, yOf(0.25f)), strokeWidth = 1f, pathEffect = dash)
            drawLine(midLine.copy(alpha = 0.6f), Offset(pad, yOf(0.75f)), Offset(pad + w, yOf(0.75f)), strokeWidth = 1f, pathEffect = dash)

            val total = curve.size
            if (valid.size >= 2) {
                // 面积（相对 50% 中线）
                val fillPath = Path()
                var started = false
                var lastX = 0f
                for ((i, v) in curve.withIndex()) {
                    if (v < 0f) continue
                    val x = xOf(i, total)
                    val y = yOf(v)
                    if (!started) {
                        fillPath.moveTo(x, yOf(0.5f))
                        fillPath.lineTo(x, y)
                        started = true
                    } else {
                        fillPath.lineTo(x, y)
                    }
                    lastX = x
                }
                if (started) {
                    fillPath.lineTo(lastX, yOf(0.5f))
                    fillPath.close()
                    drawPath(fillPath, fill)
                }
                // 折线（未分析区间断开）
                val linePath = Path()
                var penDown = false
                for ((i, v) in curve.withIndex()) {
                    if (v < 0f) {
                        penDown = false
                        continue
                    }
                    val x = xOf(i, total)
                    val y = yOf(v)
                    if (!penDown) {
                        linePath.moveTo(x, y)
                        penDown = true
                    } else {
                        linePath.lineTo(x, y)
                    }
                }
                drawPath(linePath, line, style = Stroke(width = 2.4f))
            }
            if (total > 0) {
                val cx = xOf(current.coerceIn(0, total - 1), total)
                drawLine(curColor.copy(alpha = 0.55f), Offset(cx, topPad), Offset(cx, h - botPad), strokeWidth = 1f)
                val cv = curve.getOrNull(current) ?: -1f
                if (cv >= 0f) {
                    drawCircle(curColor, radius = 4.5f, center = Offset(cx, yOf(cv)))
                }
            }
        }
    }
}
