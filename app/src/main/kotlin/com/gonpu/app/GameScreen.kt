package com.gonpu.app

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.TextButton
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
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
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.gonpu.engine.EngineState
import com.gonpu.engine.analyze.AnalyzeSnapshot
import com.gonpu.engine.coord.Coord
import java.util.Locale
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 「对弈」页：19 路人（黑）机（白）对弈；默认关闭候选/形势（可在「更多」里打开）。
 * 顶部「← 回分析」切回分析主页；分析开关在引擎就绪横条上。
 */
@Composable
fun GameScreen(vm: DebugViewModel, onOpenAnalysis: () -> Unit) {
    val ui by vm.ui.collectAsState()
    val g by vm.game.collectAsState()
    val settings by vm.settings.collectAsState()
    val scroll = rememberScrollState()
    var menuOpen by remember { mutableStateOf(false) }

    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/x-go-sgf"),
    ) { uri -> if (uri != null) vm.exportGameSgf(uri) }

    val engineAlive = ui.state is EngineState.Ready ||
        ui.state is EngineState.Analyzing ||
        ui.state is EngineState.Searching

    LaunchedEffect(Unit) { vm.onGameTabEnter() }
    LaunchedEffect(ui.state) {
        if (ui.state is EngineState.Ready) vm.onGameEngineReady()
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scroll)
            .padding(horizontal = 10.dp, vertical = 8.dp),
    ) {
        // ---- 标题 + 回分析 ----
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Text("对弈", fontSize = 18.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            OutlinedButton(
                onClick = onOpenAnalysis,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
            ) { Text("← 回分析", fontSize = 13.sp) }
        }
        Spacer(Modifier.height(6.dp))

        // ---- 引擎状态（含分析开关） ----
        EngineStatusRow(
            ui = ui,
            onStart = vm::start,
            alive = engineAlive,
            busy = ui.busy,
            analyzeOn = g.analyzeOn,
            onToggleAnalyze = vm::toggleAnalyze,
        )
        Spacer(Modifier.height(6.dp))

        WinrateBar(g.toMove, ui.analyze)
        Spacer(Modifier.height(6.dp))

        GameBoard(
            cells = g.cells,
            lastX = g.lastX,
            lastY = g.lastY,
            toMove = g.toMove,
            showOwnership = g.showOwnership,
            showCandidates = g.showCandidates,
            analyze = ui.analyze,
            candidateLimit = settings.candidateCount,
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f),
            onTap = vm::onBoardTap,
        )
        Spacer(Modifier.height(6.dp))

        val sideText = if (g.toMove == 1) "黑方行棋" else "白方行棋"
        val who = when {
            g.twoPlayer -> "（双人）"
            g.toMove == g.humanColor -> "（你）"
            else -> "（AI）"
        }
        Text(
            "第 ${g.moveCount} 手 · $sideText$who · 提子 黑 ${g.capturedByBlack} / 白 ${g.capturedByWhite}",
            style = MaterialTheme.typography.bodySmall,
        )
        Text(
            "贴目 ${settings.komi} · ${settings.rules} · " +
                (if (settings.twoPlayer) "双人对弈" else if (settings.playerColor == 1) "你执黑" else "你执白") +
                " · 让子 ${settings.handicap}（设置页可改，新局生效）",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        g.result?.let { res ->
            Spacer(Modifier.height(4.dp))
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    "对局结束：$res",
                    modifier = Modifier.padding(8.dp),
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 13.sp,
                )
            }
        }

        // ---- 操作按钮 ----
        Spacer(Modifier.height(6.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
            OutlinedButton(
                onClick = vm::newMatch,
                enabled = !g.busy && engineAlive,
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(horizontal = 2.dp, vertical = 4.dp),
            ) { Text("重开", fontSize = 12.sp, maxLines = 1) }
            OutlinedButton(
                onClick = vm::undoMove,
                enabled = !g.busy && engineAlive && g.moveCount > 0,
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(horizontal = 2.dp, vertical = 4.dp),
            ) { Text("悔棋", fontSize = 12.sp, maxLines = 1) }
            OutlinedButton(
                onClick = vm::passMove,
                enabled = !g.busy && engineAlive && !g.aiThinking && g.result == null &&
                    (g.twoPlayer || g.toMove == g.humanColor),
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(horizontal = 2.dp, vertical = 4.dp),
            ) { Text("停一手", fontSize = 12.sp, maxLines = 1) }
            OutlinedButton(
                onClick = vm::resign,
                enabled = g.result == null && !g.busy,
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(horizontal = 2.dp, vertical = 4.dp),
            ) { Text("认输", fontSize = 12.sp, maxLines = 1) }
        }
        Spacer(Modifier.height(4.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
            if (g.aiThinking) {
                OutlinedButton(
                    onClick = vm::cancelAi,
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 2.dp, vertical = 4.dp),
                ) { Text("取消思考", fontSize = 12.sp, maxLines = 1) }
            } else {
                OutlinedButton(
                    onClick = vm::aiMoveNow,
                    enabled = engineAlive && !g.busy && g.result == null && !g.twoPlayer && g.toMove != g.humanColor,
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 2.dp, vertical = 4.dp),
                ) { Text("AI 走一手", fontSize = 12.sp, maxLines = 1) }
            }
            Box(modifier = Modifier.weight(1f)) {
                OutlinedButton(
                    onClick = { menuOpen = true },
                    modifier = Modifier.fillMaxWidth(),
                    contentPadding = PaddingValues(horizontal = 2.dp, vertical = 4.dp),
                ) { Text("更多 ▾", fontSize = 12.sp, maxLines = 1) }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    DropdownMenuItem(
                        text = { Text(if (g.showOwnership) "形势: 开 ✓" else "形势: 关") },
                        onClick = { vm.toggleOwnership(); menuOpen = false },
                    )
                    DropdownMenuItem(
                        text = { Text(if (g.showCandidates) "候选: 开 ✓" else "候选: 关") },
                        onClick = { vm.toggleCandidates(); menuOpen = false },
                    )
                    DropdownMenuItem(
                        text = { Text("结束数子（估计）") },
                        onClick = {
                            menuOpen = false
                            vm.requestEndEstimate()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("导出对局 SGF") },
                        onClick = {
                            menuOpen = false
                            exportLauncher.launch("gonpu-game-${System.currentTimeMillis() / 1000}.sgf")
                        },
                    )
                }
            }
        }

        // ---- AI 强度（时间档 / 访问数档） ----
        if (!g.twoPlayer) {
            Spacer(Modifier.height(4.dp))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("AI 强度:", style = MaterialTheme.typography.bodySmall)
                for ((mode, label) in listOf("time" to "时间档", "visits" to "访问数档")) {
                    OutlinedButton(
                        onClick = { vm.setAiMode(mode) },
                        modifier = Modifier.height(32.dp),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                    ) {
                        Text(
                            label,
                            fontSize = 11.sp,
                            fontWeight = if (g.aiMode == mode) FontWeight.Bold else FontWeight.Normal,
                            color = if (g.aiMode == mode) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
            }
            Spacer(Modifier.height(2.dp))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                if (g.aiMode == "time") {
                    for (sec in listOf(5, 10, 20, 30)) {
                        val selected = g.aiSeconds == sec
                        OutlinedButton(
                            onClick = { vm.setAiSeconds(sec) },
                            modifier = Modifier.weight(1f).height(32.dp),
                            contentPadding = PaddingValues(0.dp),
                        ) {
                            Text(
                                "${sec}s",
                                fontSize = 11.sp,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                                color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }
                } else {
                    for (v in listOf(300, 1000, 3000, 10000)) {
                        val selected = g.aiVisits == v
                        val label = if (v >= 1000) "${v / 1000}k" else "$v"
                        OutlinedButton(
                            onClick = { vm.setAiVisits(v) },
                            modifier = Modifier.weight(1f).height(32.dp),
                            contentPadding = PaddingValues(0.dp),
                        ) {
                            Text(
                                label,
                                fontSize = 11.sp,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                                color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }
                }
            }
        }

        // ---- 分析摘要 ----
        Spacer(Modifier.height(6.dp))
        AnalyzeSummary(ui.analyze, g.toMove, g.analyzeOn)

        // ---- 状态行（只显示人话，引擎原始日志留在调试页） ----
        if (g.status.isNotEmpty()) {
            Spacer(Modifier.height(4.dp))
            Text(
                g.status,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.secondary,
            )
        }
        if (g.aiThinking) {
            Spacer(Modifier.height(4.dp))
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }
        Spacer(Modifier.height(8.dp))
    }
    g.estimate?.let { est ->
        AlertDialog(
            onDismissRequest = { vm.dismissEstimate() },
            title = { Text("终局估计", fontSize = 15.sp) },
            text = {
                Text(
                    "估计结果：$est\n\n当前版本仅展示估计（不做精确数子）；确认结束会保存棋谱到棋谱库。",
                    fontSize = 13.sp,
                )
            },
            confirmButton = {
                TextButton(onClick = vm::confirmEnd) { Text("确认结束") }
            },
            dismissButton = {
                TextButton(onClick = vm::dismissEstimate) { Text("继续下") }
            },
        )
    }
}

/** 引擎状态横条；[analyzeOn]/[onToggleAnalyze] 非空时右侧带「分析:开/关」按钮。 */
@Composable
internal fun EngineStatusRow(
    ui: DebugUiState,
    onStart: () -> Unit,
    alive: Boolean,
    busy: Boolean,
    analyzeOn: Boolean? = null,
    onToggleAnalyze: (() -> Unit)? = null,
) {
    val st = ui.state
    val (label, color) = when (st) {
        is EngineState.Ready -> "引擎就绪 (${
            String.format(Locale.US, "%.1fs", st.loadMs / 1000.0)
        })" to MaterialTheme.colorScheme.primary

        is EngineState.Analyzing -> "分析中" to MaterialTheme.colorScheme.primary
        is EngineState.Searching -> "AI 思考中" to MaterialTheme.colorScheme.primary
        is EngineState.Launching, is EngineState.Warming ->
            "加载中… ${ui.elapsedSec}s（首次可能 1–2 分钟）" to MaterialTheme.colorScheme.tertiary

        is EngineState.Failed -> "引擎失败: ${st.kind}" to MaterialTheme.colorScheme.error
        EngineState.Unconfigured -> "引擎未启动" to MaterialTheme.colorScheme.onSurfaceVariant
        EngineState.Stopped -> "引擎已停止" to MaterialTheme.colorScheme.onSurfaceVariant
    }
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier
                        .width(8.dp)
                        .height(8.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .background(color),
                )
                Spacer(Modifier.width(6.dp))
                Text(label, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                if (analyzeOn != null && onToggleAnalyze != null && alive) {
                    OutlinedButton(
                        onClick = onToggleAnalyze,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                    ) {
                        Text(
                            if (analyzeOn) "分析:开" else "分析:关",
                            fontSize = 11.sp,
                            maxLines = 1,
                        )
                    }
                    Spacer(Modifier.width(4.dp))
                }
                if (!alive && !busy) {
                    Button(onClick = onStart, contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp)) {
                        Text("启动引擎", fontSize = 12.sp)
                    }
                }
            }
            if (!alive && st !is EngineState.Launching && st !is EngineState.Warming) {
                Spacer(Modifier.height(4.dp))
                Text(
                    "模型: ${ui.modelSummary.ifEmpty { "—" }}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    "首次使用请到「模型」页导入模型，「调试」页导入运行库；点「启动引擎」加载模型。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.tertiary,
                )
                if (ui.failureHint.isNotEmpty() && st is EngineState.Failed) {
                    Text(
                        "提示: ${ui.failureHint}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        }
    }
}

/** 胜率条（黑左白右，按黑方胜率填充；数据来自当前行棋方视角的 rootInfo）。 */
@Composable
internal fun WinrateBar(toMove: Int, analyze: AnalyzeSnapshot?) {
    val stmWin = analyze?.rootWinrate
    val blackWin = stmWin?.let { if (toMove == 1) it else 1f - it }
    val stmLead = analyze?.rootScoreLead
    val blackLead = stmLead?.let { if (toMove == 1) it else -it }
    val visits = analyze?.rootVisits

    Column(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                if (blackWin != null) "黑 ${pct(blackWin)}" else "黑 —",
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                color = Color(0xFF111111),
                modifier = Modifier
                    .background(Color(0xFFFFFFFF), RoundedCornerShape(3.dp))
                    .padding(horizontal = 6.dp, vertical = 2.dp),
            )
            Spacer(Modifier.weight(1f))
            Text(
                if (blackLead != null) {
                    if (blackLead >= 0) "黑领先 ${String.format(Locale.US, "%.1f", blackLead)} 目"
                    else "白领先 ${String.format(Locale.US, "%.1f", -blackLead)} 目"
                } else "目差 —",
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.weight(1f))
            Text(
                if (blackWin != null) "白 ${pct(1f - blackWin)}" else "白 —",
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                color = Color(0xFF111111),
                modifier = Modifier
                    .background(Color(0xFFEEEEEE), RoundedCornerShape(3.dp))
                    .padding(horizontal = 6.dp, vertical = 2.dp),
            )
        }
        Spacer(Modifier.height(4.dp))
        Row(
            Modifier
                .fillMaxWidth()
                .height(14.dp)
                .clip(RoundedCornerShape(7.dp))
                .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.4f), RoundedCornerShape(7.dp)),
        ) {
            val bw = (blackWin ?: 0.5f).coerceIn(0.02f, 0.98f)
            Box(
                Modifier
                    .weight(bw)
                    .height(14.dp)
                    .background(Color(0xFF1A1A1A)),
            )
            Box(
                Modifier
                    .weight(1f - bw)
                    .height(14.dp)
                    .background(Color(0xFFF2F2F2)),
            )
        }
        Spacer(Modifier.height(2.dp))
        Text(
            if (visits != null) "visits $visits" else "等待分析数据…",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/**
 * 19 路棋盘 Canvas（对弈/分析共用）。
 * 候选点参考 LizzieYzy 风格：彩色圆底 + 序号，旁边胜率百分比标签。
 */
@Composable
internal fun GameBoard(
    cells: List<Int>,
    lastX: Int,
    lastY: Int,
    toMove: Int,
    showOwnership: Boolean,
    showCandidates: Boolean,
    analyze: AnalyzeSnapshot?,
    variation: List<VariationStone> = emptyList(),
    candidateLimit: Int = 3,
    modifier: Modifier = Modifier,
    onTap: (Int, Int) -> Unit,
) {
    val textMeasurer = rememberTextMeasurer()
    val n = 19
    val woodColor = Color(0xFFE2B56F)
    val lineColor = Color(0xFF4A3520)

    Canvas(
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(woodColor)
            .pointerInput(Unit) {
                detectTapGestures { off ->
                    val minDim = min(size.width.toFloat(), size.height.toFloat())
                    val cell = minDim / (n + 1f)
                    val pad = (minDim - cell * (n - 1)) / 2f
                    val gx = (off.x - pad) / cell
                    val gy = (off.y - pad) / cell
                    val xi = gx.roundToInt()
                    val yi = gy.roundToInt()
                    if (xi in 0 until n && yi in 0 until n &&
                        abs(gx - xi) <= 0.55f && abs(gy - yi) <= 0.55f
                    ) {
                        onTap(xi, yi)
                    }
                }
            },
    ) {
        val minDim = min(size.width, size.height)
        val cell = minDim / (n + 1f)
        val pad = (minDim - cell * (n - 1)) / 2f
        val gridEnd = pad + cell * (n - 1)

        // 网格
        for (i in 0 until n) {
            val p = pad + i * cell
            val w = if (i == 0 || i == n - 1) 2.2f else 1.3f
            drawLine(lineColor, Offset(p, pad), Offset(p, gridEnd), strokeWidth = w)
            drawLine(lineColor, Offset(pad, p), Offset(gridEnd, p), strokeWidth = w)
        }
        // 星位
        for (sx in intArrayOf(3, 9, 15)) {
            for (sy in intArrayOf(3, 9, 15)) {
                drawCircle(lineColor, radius = cell * 0.11f, center = Offset(pad + sx * cell, pad + sy * cell))
            }
        }

        // 形势判断（ownership，换算成黑方视角）；变化预览时隐藏以保证预览清晰
        val previewing = variation.isNotEmpty()
        val own = analyze?.ownership
        if (showOwnership && !previewing && own != null && own.size == n * n) {
            for (yi in 0 until n) {
                for (xi in 0 until n) {
                    val v = own[yi * n + xi]
                    val blackPos = if (toMove == 1) v else -v
                    val a = minOf(1f, abs(blackPos)) * 0.55f
                    if (a > 0.03f) {
                        val c = if (blackPos > 0) Color(0xFF000000) else Color(0xFFFFFFFF)
                        drawRoundRect(
                            color = c.copy(alpha = a),
                            topLeft = Offset(pad + xi * cell - cell * 0.43f, pad + yi * cell - cell * 0.43f),
                            size = Size(cell * 0.86f, cell * 0.86f),
                            cornerRadius = CornerRadius(cell * 0.16f),
                        )
                    }
                }
            }
        }

        // 棋子
        for (yi in 0 until n) {
            for (xi in 0 until n) {
                val v = cells.getOrNull(yi * n + xi) ?: 0
                if (v == 0) continue
                val center = Offset(pad + xi * cell, pad + yi * cell)
                val r = cell * 0.47f
                if (v == 1) {
                    drawCircle(Color(0xFF1B1B1B), r, center)
                    drawCircle(Color(0xFF5A5A5A), r, center, style = Stroke(width = cell * 0.045f))
                } else {
                    drawCircle(Color(0xFFFAFAFA), r, center)
                    drawCircle(Color(0xFF9E9E9E), r, center, style = Stroke(width = cell * 0.045f))
                }
            }
        }

        // 最后一手标记（变化预览时隐藏）
        if (!previewing && lastX in 0 until n && lastY in 0 until n) {
            val center = Offset(pad + lastX * cell, pad + lastY * cell)
            drawCircle(Color(0xFFE53935), radius = cell * 0.15f, center = center)
        }

        // 候选点（LizzieYzy 风格：彩色圆 + 序号，旁标胜率%）；变化预览时隐藏
        if (showCandidates && !previewing) {
            val palette = intArrayOf(
                0xFF009688.toInt(),
                0xFF3F51B5.toInt(),
                0xFFEF6C00.toInt(),
                0xFF8E24AA.toInt(),
                0xFF00838F.toInt(),
            )
            val top = analyze?.moves.orEmpty()
                .sortedBy { it.order ?: Int.MAX_VALUE }
                .take(candidateLimit.coerceIn(1, 5))
            top.forEachIndexed { idx, mv ->
                val p = Coord.fromGtp(mv.move) ?: return@forEachIndexed
                val center = Offset(pad + p.first * cell, pad + p.second * cell)
                val base = Color(palette[idx % palette.size])
                drawCircle(base.copy(alpha = 0.92f), radius = cell * 0.40f, center = center)
                drawCircle(Color.White, radius = cell * 0.40f, center = center, style = Stroke(width = cell * 0.05f))
                val rankLayout = textMeasurer.measure(
                    AnnotatedString("${idx + 1}"),
                    style = TextStyle(color = Color.White, fontSize = (cell * 0.36f).toSp(), fontWeight = FontWeight.Bold),
                )
                drawText(
                    rankLayout,
                    topLeft = Offset(center.x - rankLayout.size.width / 2f, center.y - rankLayout.size.height / 2f),
                )
                mv.winrate?.let { wr ->
                    val label = "${(wr * 100f).roundToInt()}"
                    val labelLayout = textMeasurer.measure(
                        AnnotatedString(label),
                        style = TextStyle(color = Color(0xFF212121), fontSize = (cell * 0.26f).toSp(), fontWeight = FontWeight.Bold),
                    )
                    val lx = (center.x + cell * 0.34f).coerceAtMost(pad + gridEnd + cell * 0.4f)
                    val ly = (center.y - cell * 0.52f).coerceAtLeast(pad - cell * 0.35f)
                    drawRoundRect(
                        color = Color(0xCCFFF8E1),
                        topLeft = Offset(lx - 2f, ly - 1f),
                        size = Size(labelLayout.size.width + 4f, labelLayout.size.height + 2f),
                        cornerRadius = CornerRadius(cell * 0.08f),
                    )
                    drawText(labelLayout, topLeft = Offset(lx, ly))
                }
            }
        }

        // 变化预览（zhizi-web 风格：半透明棋子 + 虚线描边 + 手数；不写入棋谱）
        if (previewing) {
            val dash = PathEffect.dashPathEffect(floatArrayOf(cell * 0.16f, cell * 0.16f), 0f)
            for (vm in variation) {
                if (vm.x !in 0 until n || vm.y !in 0 until n) continue
                val center = Offset(pad + vm.x * cell, pad + vm.y * cell)
                val r = cell * 0.40f
                val isBlack = vm.color == 1
                drawCircle(
                    (if (isBlack) Color(0xFF1A1A1A) else Color(0xFFF0F0F0)).copy(alpha = 0.65f),
                    radius = r, center = center,
                )
                drawCircle(
                    if (isBlack) Color(0xFFE8B931) else Color(0xFF4A9EFF),
                    radius = r, center = center,
                    style = Stroke(width = cell * 0.055f, pathEffect = dash),
                )
                val numLayout = textMeasurer.measure(
                    AnnotatedString("${vm.number}"),
                    style = TextStyle(
                        color = if (isBlack) Color.White else Color(0xFF1A1A1A),
                        fontSize = (cell * 0.30f).toSp(),
                        fontWeight = FontWeight.Bold,
                    ),
                )
                drawText(
                    numLayout,
                    topLeft = Offset(
                        center.x - numLayout.size.width / 2f,
                        center.y - numLayout.size.height / 2f,
                    ),
                )
            }
        }
    }
}

@Composable
internal fun AnalyzeSummary(analyze: AnalyzeSnapshot?, toMove: Int, analyzeOn: Boolean) {
    val top = analyze?.moves.orEmpty().sortedBy { it.order ?: Int.MAX_VALUE }.take(3)
    if (top.isEmpty()) {
        Text(
            if (analyzeOn) "分析：等待第一帧…" else "分析已关闭",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        return
    }
    Column(Modifier.fillMaxWidth()) {
        top.forEachIndexed { idx, mv ->
            val wr = mv.winrate?.let { pct(if (toMove == 1) it else 1f - it) } ?: "—"
            val visits = mv.visits ?: 0
            val pv = if (mv.pv.isNotEmpty()) " PV " + mv.pv.take(6).joinToString(" ") else ""
            Text(
                "${idx + 1}. ${mv.move}  黑胜率 $wr · $visits visits$pv",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
            )
        }
    }
}

internal fun pct(v: Float): String = String.format(Locale.US, "%.1f%%", v * 100f)
