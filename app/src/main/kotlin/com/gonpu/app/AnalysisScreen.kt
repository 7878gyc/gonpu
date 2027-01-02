package com.gonpu.app

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.gonpu.engine.EngineState
import java.util.Locale
import kotlin.math.roundToInt

/**
 * 主页「分析」：棋谱树 + play 落子（默认黑白交替）+ 胜率曲线（LizzieYzy 风格）
 * + 候选/形势叠加 + 分支切换 + SGF 导入导出（含带分析棋谱）。
 */
@Composable
fun AnalysisScreen(vm: DebugViewModel, onOpenGame: () -> Unit) {
    val ui by vm.ui.collectAsState()
    val a by vm.analysis.collectAsState()
    val scroll = rememberScrollState()
    var menuOpen by remember { mutableStateOf(false) }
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

    LaunchedEffect(Unit) { vm.onAnalysisTabEnter() }
    LaunchedEffect(ui.state) {
        if (ui.state is EngineState.Ready) vm.onAnalysisEngineReady()
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scroll)
            .padding(horizontal = 10.dp, vertical = 8.dp),
    ) {
        // ---- 标题 + 对弈入口 ----
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Text(
                "AI 分析",
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f),
            )
            Button(
                onClick = onOpenGame,
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 4.dp),
            ) {
                Text("对弈 →", fontSize = 13.sp)
            }
        }
        Spacer(Modifier.height(6.dp))

        // ---- 引擎状态（含分析开关） ----
        EngineStatusRow(
            ui = ui,
            onStart = vm::start,
            alive = engineAlive,
            busy = ui.busy,
            analyzeOn = a.analyzeOn,
            onToggleAnalyze = vm::analysisToggleAnalyze,
        )
        Spacer(Modifier.height(6.dp))

        // ---- 胜率曲线 + 胜率条 ----
        WinrateBar(a.toMove, ui.analyze)
        Spacer(Modifier.height(4.dp))
        val curBlack = a.curve.getOrNull(a.curveCurrent)?.takeIf { it >= 0f }
        Text(
            "胜率曲线 · 第 ${a.moveNumber} 手" + (curBlack?.let { " · 黑 ${pct(it)}" } ?: " · —"),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(2.dp))
        WinrateCurve(
            curve = a.curve,
            current = a.curveCurrent,
            onJump = vm::analysisJumpToPly,
            modifier = Modifier
                .fillMaxWidth()
                .height(74.dp),
        )
        Spacer(Modifier.height(6.dp))

        // ---- 棋盘 ----
        GameBoard(
            cells = a.cells,
            lastX = a.lastX,
            lastY = a.lastY,
            toMove = a.toMove,
            showOwnership = a.showOwnership,
            showCandidates = a.showCandidates,
            analyze = ui.analyze,
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f),
            onTap = vm::onAnalysisTap,
        )
        Spacer(Modifier.height(4.dp))

        // ---- 一行图标：最前 / 上一步 / 下一步 / 最后 ---- + 更多 ----
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            IconButton(
                onClick = vm::analysisFirst,
                enabled = a.canPrev,
                modifier = Modifier.size(40.dp),
            ) { Text("|◀", fontSize = 14.sp, color = if (a.canPrev) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.3f)) }
            IconButton(
                onClick = vm::analysisPrev,
                enabled = a.canPrev,
                modifier = Modifier.size(40.dp),
            ) { Text("◀", fontSize = 16.sp, color = if (a.canPrev) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.3f)) }
            Text(
                "第 ${a.moveNumber} 手 · 轮${if (a.toMove == 1) "黑" else "白"}",
                fontSize = 12.sp,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
            IconButton(
                onClick = vm::analysisNext,
                enabled = a.canNext,
                modifier = Modifier.size(40.dp),
            ) { Text("▶", fontSize = 16.sp, color = if (a.canNext) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.3f)) }
            IconButton(
                onClick = vm::analysisLast,
                enabled = a.canNext,
                modifier = Modifier.size(40.dp),
            ) { Text("▶|", fontSize = 14.sp, color = if (a.canNext) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.3f)) }
            Spacer(Modifier.weight(1f))
            Box {
                OutlinedButton(
                    onClick = { menuOpen = true },
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                ) { Text("更多 ▾", fontSize = 12.sp) }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    DropdownMenuItem(
                        text = { Text("清空 / 新棋谱") },
                        onClick = { menuOpen = false; vm.analysisClear() },
                    )
                    DropdownMenuItem(
                        text = { Text("删除当前分支") },
                        onClick = { menuOpen = false; vm.analysisDeleteBranch() },
                    )
                    DropdownMenuItem(
                        text = { Text(if (a.autoAlternate) "黑白交替落子: 开 ✓" else "黑白交替落子: 关（手动选色）") },
                        onClick = { vm.analysisToggleAlternate(); menuOpen = false },
                    )
                    DropdownMenuItem(
                        text = { Text(if (a.brush == 1) "手动落子颜色: 黑 ✓" else "手动落子颜色: 黑") },
                        onClick = { vm.analysisSetBrush(1); menuOpen = false },
                    )
                    DropdownMenuItem(
                        text = { Text(if (a.brush == 2) "手动落子颜色: 白 ✓" else "手动落子颜色: 白") },
                        onClick = { vm.analysisSetBrush(2); menuOpen = false },
                    )
                    DropdownMenuItem(
                        text = { Text(if (a.showOwnership) "形势判断: 开 ✓" else "形势判断: 关") },
                        onClick = { vm.analysisToggleOwnership(); menuOpen = false },
                    )
                    DropdownMenuItem(
                        text = { Text(if (a.showCandidates) "候选点: 开 ✓" else "候选点: 关") },
                        onClick = { vm.analysisToggleCandidates(); menuOpen = false },
                    )
                    DropdownMenuItem(
                        text = { Text("导入 SGF…") },
                        onClick = {
                            menuOpen = false
                            importLauncher.launch(arrayOf("*/*"))
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("导出 SGF") },
                        onClick = {
                            menuOpen = false
                            exportAnalyzed = false
                            exportLauncher.launch("gonpu-analysis-${System.currentTimeMillis() / 1000}.sgf")
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("导出带分析 SGF（LizzieYzy 兼容）") },
                        onClick = {
                            menuOpen = false
                            exportAnalyzed = true
                            exportLauncher.launch("gonpu-analysis-${System.currentTimeMillis() / 1000}-kata.sgf")
                        },
                    )
                }
            }
        }

        // ---- 分支切换（同一父节点多个变化时） ----
        if (a.branchCount > 1) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.padding(vertical = 2.dp),
            ) {
                OutlinedButton(
                    onClick = vm::analysisBranchPrev,
                    enabled = a.branchIndex > 1,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                ) { Text("◀ 变化", fontSize = 11.sp) }
                Text(
                    "分支 ${a.branchIndex}/${a.branchCount}（第 ${a.moveNumber} 手）",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.secondary,
                )
                OutlinedButton(
                    onClick = vm::analysisBranchNext,
                    enabled = a.branchIndex < a.branchCount,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                ) { Text("变化 ▶", fontSize = 11.sp) }
            }
        }

        Text(
            if (a.autoAlternate) {
                "点空点落子（黑白自动交替）；用 ◀ ▶ 或点击胜率曲线前后翻看，落不同点会形成变化分支。"
            } else {
                "手动选色模式：当前落子颜色为${if (a.brush == 1) "黑" else "白"}（更多菜单可切换）。"
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        // ---- 最佳点 / 候选 ----
        Spacer(Modifier.height(6.dp))
        AnalyzeSummary(ui.analyze, a.toMove, a.analyzeOn)

        if (a.status.isNotEmpty()) {
            Spacer(Modifier.height(4.dp))
            Text(
                a.status,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.secondary,
            )
        }
        Spacer(Modifier.height(8.dp))
    }
}

/**
 * 胜率曲线（LizzieYzy 风格）：横轴手数、纵轴黑方胜率（上=黑优）。
 * [curve] 每个元素为黑方胜率 0..1；-1 表示该手未分析（断线跳过）。
 */
@Composable
private fun WinrateCurve(
    curve: List<Float>,
    current: Int,
    onJump: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val bg = Color(0xFF23262D)
    val midLine = Color(0xFF5A6170)
    val line = Color(0xFFFFB74D)
    val fill = Color(0x33FFB74D)
    val curColor = Color(0xFF29B6F6)

    Box(modifier = modifier.clip(RoundedCornerShape(6.dp)).background(bg)) {
        val valid = curve.withIndex().filter { it.value >= 0f }
        if (valid.isEmpty()) {
            Text(
                "等待分析数据以生成胜率曲线…",
                fontSize = 11.sp,
                color = Color(0xFFB0B6C3),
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

            // 50% 中线 + 上下 25/75 虚线
            drawLine(midLine, Offset(pad, yOf(0.5f)), Offset(pad + w, yOf(0.5f)), strokeWidth = 1.4f)
            val dash = PathEffect.dashPathEffect(floatArrayOf(6f, 6f), 0f)
            drawLine(midLine.copy(alpha = 0.45f), Offset(pad, yOf(0.25f)), Offset(pad + w, yOf(0.25f)), strokeWidth = 1f, pathEffect = dash)
            drawLine(midLine.copy(alpha = 0.45f), Offset(pad, yOf(0.75f)), Offset(pad + w, yOf(0.75f)), strokeWidth = 1f, pathEffect = dash)

            val total = curve.size
            // 面积填充（相对 50% 中线）
            if (valid.size >= 2) {
                val fillPath = Path()
                var started = false
                var lastX = 0f
                var lastY = 0f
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
                    lastY = lastY
                }
                if (started) {
                    fillPath.lineTo(lastX, yOf(0.5f))
                    fillPath.close()
                    drawPath(fillPath, fill)
                }
                // 折线（跨越未分析区间用断线）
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
                drawPath(linePath, line, style = Stroke(width = 2.6f))
            }
            // 当前手竖线 + 圆点
            if (total > 0) {
                val cx = xOf(current.coerceIn(0, total - 1), total)
                drawLine(curColor.copy(alpha = 0.6f), Offset(cx, topPad), Offset(cx, h - botPad), strokeWidth = 1f)
                val cv = curve.getOrNull(current) ?: -1f
                if (cv >= 0f) {
                    drawCircle(curColor, radius = 4.5f, center = Offset(cx, yOf(cv)))
                }
            }
        }
    }
}

private fun formatPct(v: Float): String = String.format(Locale.US, "%.1f%%", v * 100f)
