package com.gonpu.app

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.gonpu.engine.EngineState
import com.gonpu.engine.analyze.AnalyzeSnapshot
import com.gonpu.engine.analyze.MoveInfo
import com.gonpu.engine.game.Stone
import com.gonpu.engine.game.TreeLayout
import com.gonpu.engine.game.TreeLayoutNode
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
            val previewing = a.variationMoves.isNotEmpty()
            GameBoard(
                cells = a.cells,
                lastX = a.lastX,
                lastY = a.lastY,
                toMove = a.toMove,
                showOwnership = a.showOwnership && !previewing,
                showCandidates = a.showCandidates && !previewing,
                analyze = ui.analyze,
                variation = a.variationMoves,
                candidateLimit = a.candidateCount,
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
                a.status.ifEmpty {
                    when {
                        !engineAlive -> "引擎未就绪"
                        !a.analyzeOn -> "分析已关闭"
                        else -> "分析中…"
                    }
                },
                fontSize = 10.sp,
                color = TextMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = 8.dp),
            )
        }
        // 实时速度小字（visits/s；未分析/引擎未运行显示 —）
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp),
        ) {
            val speed = ui.visitsPerSec
            Text(
                "实时速度 " + (speed?.let { String.format(Locale.US, "%,d", it) } ?: "—") + " visits/s",
                fontSize = 10.sp,
                color = TextMuted,
                fontFamily = FontFamily.Monospace,
            )
            if (ui.analyze?.root != null) {
                Spacer(Modifier.width(8.dp))
                val stmWin = ui.analyze?.rootWinrate
                val blackWin = stmWin?.let { if (a.toMove == 1) it else 1f - it }
                Text(
                    "黑胜率 " + (blackWin?.let { String.format(Locale.US, "%.1f%%", it * 100f) } ?: "—"),
                    fontSize = 10.sp,
                    color = TextMuted,
                    fontFamily = FontFamily.Monospace,
                )
            }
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
                        "variation" -> VariationTab(ui.analyze, a, vm)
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

/** 落子树：节点图（zhizi-web MoveTree 样式）——主线横向延伸、分支下方虚线连接；点节点跳转，长按删除分支。 */
@Composable
private fun TreeTab(a: AnalysisUiState, vm: DebugViewModel) {
    val layout = a.layout
    if (layout.nodes.size <= 1) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("尚无落子。点棋盘空点落子开始分析。", fontSize = 12.sp, color = TextMuted)
        }
        return
    }
    val density = LocalDensity.current
    val textMeasurer = rememberTextMeasurer()
    val hScroll = rememberScrollState()
    val vScroll = rememberScrollState()
    var pendingDelete by remember { mutableStateOf<Int?>(null) }
    val pulse by rememberInfiniteTransition(label = "treePulse").animateFloat(
        initialValue = 0.2f,
        targetValue = 0.5f,
        animationSpec = infiniteRepeatable(tween(1000), RepeatMode.Reverse),
        label = "pulse",
    )
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val viewportPx = with(density) { maxWidth.toPx() }
        LaunchedEffect(a.currentNodeId, layout) {
            val cur = layout.nodes.firstOrNull { it.id == a.currentNodeId } ?: return@LaunchedEffect
            val targetPx = with(density) { cur.x.dp.toPx() } - viewportPx / 2f
            hScroll.animateScrollTo(targetPx.toInt().coerceAtLeast(0))
        }
        Column(Modifier.fillMaxSize()) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (a.currentNodeId != 0) {
                    Text(
                        "删除当前分支",
                        fontSize = 10.sp,
                        color = TextMuted,
                        modifier = Modifier
                            .clip(RoundedCornerShape(4.dp))
                            .clickable { pendingDelete = a.currentNodeId }
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                }
            }
            Box(
                Modifier
                    .fillMaxSize()
                    .verticalScroll(vScroll)
                    .horizontalScroll(hScroll),
            ) {
                Canvas(
                    modifier = Modifier
                        .size(layout.width.dp, layout.height.dp)
                        .pointerInput(layout, a.currentNodeId) {
                            detectTapGestures(
                                onTap = { off ->
                                    val hit = hitNode(layout, off.x, off.y, density.density)
                                    if (hit != null && hit.id != a.currentNodeId) vm.analysisGotoNode(hit.id)
                                },
                                onLongPress = { off ->
                                    val hit = hitNode(layout, off.x, off.y, density.density)
                                    if (hit != null && hit.id != 0) pendingDelete = hit.id
                                },
                            )
                        },
                ) {
                    val sc = density.density
                    val pos = layout.nodes.associate { it.id to Offset(it.x * sc, it.y * sc) }
                    // 连线：主线实线，分支虚线
                    for (e in layout.edges) {
                        val f = pos[e.fromId] ?: continue
                        val t = pos[e.toId] ?: continue
                        if (e.isMainBranch) {
                            drawLine(Color(0xFF868BA7), f, t, strokeWidth = 1.5f * sc)
                        } else {
                            drawLine(
                                Color(0xFF2A3A5C), f, t,
                                strokeWidth = 1f * sc,
                                pathEffect = PathEffect.dashPathEffect(floatArrayOf(4f * sc, 3f * sc), 0f),
                            )
                        }
                    }
                    // 节点圆 + 手数
                    for (n in layout.nodes) {
                        val c = Offset(n.x * sc, n.y * sc)
                        val r = 14f * sc
                        val isRoot = n.id == 0
                        if (n.isCurrent) {
                            drawCircle(Accent.copy(alpha = pulse), radius = r + 3f * sc, center = c, style = Stroke(width = sc))
                        }
                        var fill = Color(0xFF2A3A5C)
                        var strokeColor: Color? = null
                        var textColor = TextMuted
                        if (isRoot) {
                            fill = Color.Transparent
                            strokeColor = Color(0xFF868BA7)
                            textColor = Color(0xFF868BA7)
                        } else if (n.color == Stone.BLACK) {
                            fill = Color(0xFF1A1A1A)
                            textColor = Color(0xFFE0E0E0)
                        } else {
                            fill = Color(0xFFF0F0F0)
                            strokeColor = Color(0xFF8B8FA3)
                            textColor = Color(0xFF1A1A1A)
                        }
                        if (n.isCurrent) strokeColor = Accent
                        val sw = when {
                            n.isCurrent -> 2.5f * sc
                            strokeColor != null -> 1f * sc
                            else -> 0f
                        }
                        drawCircle(fill, radius = r, center = c)
                        if (sw > 0f && strokeColor != null) {
                            drawCircle(strokeColor, radius = r, center = c, style = Stroke(width = sw))
                        }
                        val label = if (isRoot) "0" else "${n.moveNumber}"
                        val tl = textMeasurer.measure(
                            AnnotatedString(label),
                            style = TextStyle(
                                color = textColor,
                                fontSize = (if (isRoot) 10 else 11).sp,
                                fontWeight = FontWeight.Bold,
                                fontFamily = FontFamily.Monospace,
                            ),
                        )
                        drawText(tl, topLeft = Offset(c.x - tl.size.width / 2f, c.y - tl.size.height / 2f))
                    }
                }
            }
        }
    }
    pendingDelete?.let { id ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text("删除分支", fontSize = 15.sp) },
            text = {
                val n = layout.nodes.firstOrNull { it.id == id }
                Text(
                    if (n == null) "确认删除此分支及其后续变化？"
                    else "确认删除第 ${n.moveNumber} 手${if (n.color == Stone.BLACK) "黑" else "白"} ${n.vertex} 及其后续变化？",
                    fontSize = 13.sp,
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    pendingDelete = null
                    vm.analysisDeleteNode(id)
                }) { Text("删除", color = Color(0xFFFF6B6B)) }
            },
            dismissButton = { TextButton(onClick = { pendingDelete = null }) { Text("取消") } },
        )
    }
}

private fun hitNode(layout: TreeLayout, xPx: Float, yPx: Float, scale: Float): TreeLayoutNode? {
    val x = xPx / scale
    val y = yPx / scale
    val r = 20f
    return layout.nodes.minByOrNull { (it.x - x) * (it.x - x) + (it.y - y) * (it.y - y) }
        ?.takeIf { (it.x - x) * (it.x - x) + (it.y - y) * (it.y - y) <= r * r }
}

/** 胜率图：扩展主线曲线（zhizi-web WinrateChart 样式）+ 黑白胜率条。 */
@Composable
private fun WinrateTab(a: AnalysisUiState, analyze: AnalyzeSnapshot?, vm: DebugViewModel) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        WinrateCurve(
            curve = a.curve,
            curveIds = a.curveIds,
            currentPly = a.curveCurrent,
            onJumpNode = vm::analysisGotoNode,
            modifier = Modifier
                .fillMaxWidth()
                .height(120.dp),
        )
        Spacer(Modifier.height(8.dp))
        val stmWin = analyze?.rootWinrate
        val blackWin = stmWin?.let { if (a.toMove == 1) it else 1f - it }
        Row(
            Modifier
                .fillMaxWidth()
                .height(18.dp)
                .clip(RoundedCornerShape(4.dp))
                .background(Color(0xFF2A3A5C).copy(alpha = 0.4f)),
        ) {
            if (blackWin == null) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text("分析后显示胜率", fontSize = 10.sp, color = TextMuted)
                }
            } else {
                val bw = blackWin.coerceIn(0.02f, 0.98f)
                Box(
                    Modifier.weight(bw).height(18.dp).background(Color(0xFF1A1A1A)),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        "${(blackWin * 100).roundToInt()}%",
                        fontSize = 10.sp, fontWeight = FontWeight.Bold, color = Color.White,
                    )
                }
                Box(
                    Modifier.weight(1f - bw).height(18.dp).background(Color(0xFFE8E8E8)),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        "${((1f - blackWin) * 100).roundToInt()}%",
                        fontSize = 10.sp, fontWeight = FontWeight.Bold, color = Color(0xFF1A1A2E),
                    )
                }
            }
        }
    }
}

/** 变化图：双列候选卡片（zhizi-web AnalysisPanel compact 样式），点选预览变化、再点取消。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun VariationTab(analyze: AnalyzeSnapshot?, a: AnalysisUiState, vm: DebugViewModel) {
    val cands = analyze?.moves.orEmpty().sortedBy { it.order ?: Int.MAX_VALUE }
        .take(a.candidateCount.coerceIn(3, 15))
    if (cands.isEmpty()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("分析后显示候选选点", fontSize = 12.sp, color = TextMuted)
        }
        return
    }
    val best = cands.mapNotNull { it.winrate }.maxOrNull() ?: 0f
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        if (a.selectedCandidate != null) {
            Text(
                "变化预览：点棋盘对应点落子；再点已选候选取消",
                fontSize = 10.sp,
                color = Accent,
            )
            Spacer(Modifier.height(4.dp))
        }
        for (rowItems in cands.withIndex().toList().chunked(2)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                rowItems.forEach { item ->
                    val idx = item.index
                    val mv = item.value
                    val wr = mv.winrate ?: best
                    val color = rankColor(idx, mv.prior ?: 0f, best - wr)
                    CandidateCard(
                        idx = idx,
                        mv = mv,
                        color = color,
                        selected = a.selectedCandidate == mv.move,
                        modifier = Modifier.weight(1f),
                        onClick = { vm.analysisSelectCandidate(mv.move) },
                    )
                }
                if (rowItems.size == 1) Spacer(Modifier.weight(1f))
            }
            Spacer(Modifier.height(6.dp))
        }
        val pv = cands.firstOrNull()?.pv.orEmpty().take(10)
        if (pv.isNotEmpty()) {
            Spacer(Modifier.height(2.dp))
            Text("主要变化", fontSize = 10.sp, color = TextMuted)
            Spacer(Modifier.height(4.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                val firstBlack = a.toMove == 1
                pv.forEachIndexed { idx, move ->
                    val isBlackMove = if (idx % 2 == 0) firstBlack else !firstBlack
                    Text(
                        "${idx + 1}.$move",
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                        color = TextMain,
                        modifier = Modifier
                            .clip(RoundedCornerShape(4.dp))
                            .background(
                                if (isBlackMove) Color(0xFF1A1A1A).copy(alpha = 0.5f)
                                else Color(0xFFF0F0F0).copy(alpha = 0.2f),
                            )
                            .padding(horizontal = 5.dp, vertical = 2.dp),
                    )
                }
            }
        }
    }
}

/** zhizi-web 候选配色：前两名蓝/黄，第三起绿色渐隐；低先验或胜率损失大 → 红。 */
private fun rankColor(idx: Int, prior: Float, winrateLoss: Float): Color {
    if (prior < 0.2f || winrateLoss > 0.15f) return Color(0xFFFF6B6B)
    if (idx == 0) return Color(0xFF4A9EFF)
    if (idx == 1) return Color(0xFFE8B931)
    val opacity = maxOf(0.3f, 1f - (idx - 2) * 0.15f)
    return Color(0xFF4ADE80).copy(alpha = opacity)
}

@Composable
private fun CandidateCard(
    idx: Int,
    mv: MoveInfo,
    color: Color,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val score = mv.scoreLead
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(if (selected) Accent.copy(alpha = 0.15f) else Color(0xFF1A1A2E).copy(alpha = 0.5f))
            .border(
                width = if (selected) 1.dp else 0.dp,
                color = if (selected) Accent.copy(alpha = 0.5f) else Color.Transparent,
                shape = RoundedCornerShape(8.dp),
            )
            .clickable { onClick() }
            .padding(horizontal = 8.dp, vertical = 6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(16.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(color.copy(alpha = 0.125f))
                    .border(1.5.dp, color, RoundedCornerShape(8.dp)),
            ) {
                Text("${idx + 1}", fontSize = 9.sp, fontWeight = FontWeight.Bold, color = color)
            }
            Spacer(Modifier.width(5.dp))
            Text(
                mv.move,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                color = Color(0xFFE0E0E0),
                fontFamily = FontFamily.Monospace,
                maxLines = 1,
            )
        }
        Spacer(Modifier.height(4.dp))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                mv.winrate?.let { String.format(Locale.US, "%.1f%%", it * 100f) } ?: "--",
                fontSize = 11.sp,
                fontFamily = FontFamily.Monospace,
                color = color,
                maxLines = 1,
            )
            Spacer(Modifier.weight(1f))
            Text(
                score?.let { String.format(Locale.US, "%+.1f", it) } ?: "--",
                fontSize = 11.sp,
                fontFamily = FontFamily.Monospace,
                color = TextMuted,
                maxLines = 1,
            )
            Spacer(Modifier.weight(1f))
            Text(
                mv.visits?.let { if (it > 1000) String.format(Locale.US, "%.1fk", it / 1000.0) else "$it" } ?: "--",
                fontSize = 11.sp,
                fontFamily = FontFamily.Monospace,
                color = Color(0xFF868BA7),
                maxLines = 1,
            )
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
 * 胜率曲线（zhizi-web WinrateChart 样式）：
 * 横轴手数（扩展主线：root→当前→首选子节点到叶），纵轴黑方胜率（上=黑优，100/50/0 刻度），
 * 50% 虚线、分析区间渐变填充 + 琥珀折线、当前手琥珀点；点击跳到对应节点。
 */
@Composable
private fun WinrateCurve(
    curve: List<Float>,
    curveIds: List<Int>,
    currentPly: Int,
    onJumpNode: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val textMeasurer = rememberTextMeasurer()
    val data = if (curve.size > 1) curve.drop(1) else emptyList()
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(Color(0xFF1A1A2E)),
    ) {
        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(data, curveIds) {
                    detectTapGestures { off ->
                        if (data.isEmpty() || curveIds.size < 2) return@detectTapGestures
                        val sc = density.density
                        val left = 35f * sc
                        val right = size.width - 10f * sc
                        val plotW = right - left
                        if (plotW <= 0f || off.x < left || off.x > right) return@detectTapGestures
                        val maxMoves = maxOf(data.size + 5, 20)
                        val xStep = plotW / maxMoves
                        val idx = ((off.x - left) / xStep).toInt()
                        if (idx in data.indices) {
                            val nodeId = curveIds.getOrNull(idx + 1) ?: return@detectTapGestures
                            onJumpNode(nodeId)
                        }
                    }
                },
        ) {
            val sc = density.density
            val plotLeft = 35f * sc
            val plotRight = size.width - 10f * sc
            val plotTop = 10f * sc
            val plotBottom = size.height - 20f * sc
            val plotW = (plotRight - plotLeft).coerceAtLeast(1f)
            val plotH = (plotBottom - plotTop).coerceAtLeast(1f)

            // 坐标轴
            drawLine(Color(0xFF2A3A5C), Offset(plotLeft, plotTop), Offset(plotLeft, plotBottom), strokeWidth = 0.5f * sc)
            drawLine(Color(0xFF2A3A5C), Offset(plotLeft, plotBottom), Offset(plotRight, plotBottom), strokeWidth = 0.5f * sc)

            // Y 轴刻度
            val labelStyle = TextStyle(color = Color(0xFF868BA7), fontSize = 9.sp)
            for ((txt, y) in listOf("100" to plotTop, "50" to plotTop + plotH * 0.5f, "0" to plotBottom)) {
                val tl = textMeasurer.measure(AnnotatedString(txt), style = labelStyle)
                drawText(tl, topLeft = Offset(plotLeft - 4f * sc - tl.size.width, y - tl.size.height / 2f))
            }

            if (data.isEmpty()) {
                val tl = textMeasurer.measure(
                    AnnotatedString("分析后显示胜率曲线"),
                    style = TextStyle(color = Color(0xFF868BA7), fontSize = 11.sp),
                )
                drawText(tl, topLeft = Offset((size.width - tl.size.width) / 2f, (size.height - tl.size.height) / 2f))
                return@Canvas
            }
            val maxMoves = maxOf(data.size + 5, 20)
            val xStep = plotW / maxMoves
            fun xOf(i: Int): Float = plotLeft + (i + 0.5f) * xStep
            fun yOf(v: Float): Float = plotBottom - v.coerceIn(0f, 1f) * plotH

            // 50% 参考线
            drawLine(
                Color(0xFF868BA7), Offset(plotLeft, yOf(0.5f)), Offset(plotRight, yOf(0.5f)),
                strokeWidth = 0.5f * sc,
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(4f * sc, 4f * sc), 0f),
            )

            // 按未分析点切段
            val segments = ArrayList<List<Pair<Int, Float>>>()
            var seg = ArrayList<Pair<Int, Float>>()
            for (i in data.indices) {
                val v = data[i]
                if (v < 0f) {
                    if (seg.isNotEmpty()) {
                        segments.add(seg)
                        seg = ArrayList()
                    }
                    continue
                }
                seg.add(i to v)
            }
            if (seg.isNotEmpty()) segments.add(seg)

            val brush = Brush.verticalGradient(
                0f to Color(0x264A9EFF),
                0.5f to Color(0x054A9EFF),
                1f to Color(0x26FF6B6B),
                startY = plotTop,
                endY = plotBottom,
            )
            for (s in segments) {
                if (s.size >= 2) {
                    val fillPath = Path()
                    fillPath.moveTo(xOf(s[0].first), plotBottom)
                    for ((i, v) in s) fillPath.lineTo(xOf(i), yOf(v))
                    fillPath.lineTo(xOf(s.last().first), plotBottom)
                    fillPath.close()
                    drawPath(fillPath, brush)
                    val linePath = Path()
                    linePath.moveTo(xOf(s[0].first), yOf(s[0].second))
                    for (k in 1 until s.size) linePath.lineTo(xOf(s[k].first), yOf(s[k].second))
                    drawPath(linePath, Color(0xFFE8B931), style = Stroke(width = 1.5f * sc))
                } else {
                    val (i, v) = s[0]
                    drawCircle(Color(0x40E8B931), radius = 4f * sc, center = Offset(xOf(i), yOf(v)))
                    drawCircle(Color(0xFFE8B931), radius = 2f * sc, center = Offset(xOf(i), yOf(v)))
                }
            }

            // 当前手标记
            if (currentPly in 1..data.size) {
                val v = data[currentPly - 1]
                if (v >= 0f) {
                    val cx = xOf(currentPly - 1)
                    val cy = yOf(v)
                    drawCircle(Color(0x4DE8B931), radius = 5f * sc, center = Offset(cx, cy))
                    drawCircle(Color(0xFFE8B931), radius = 3f * sc, center = Offset(cx, cy))
                }
            }
        }
    }
}
