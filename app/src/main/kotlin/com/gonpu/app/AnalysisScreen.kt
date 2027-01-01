package com.gonpu.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.gonpu.engine.EngineState

/**
 * 主页「分析」：自由摆子（黑/白），指定轮谁行棋，实时叠加胜率条 / 候选点 / 形势 / PV。
 * 通过 `set_position` 一次性把局面下发给引擎，再 `kata-analyze`；每次改局面自动重算。
 * 右上角「对弈 →」切换到对弈页签。
 */
@Composable
fun AnalysisScreen(vm: DebugViewModel, onOpenGame: () -> Unit) {
    val ui by vm.ui.collectAsState()
    val a by vm.analysis.collectAsState()
    val scroll = rememberScrollState()
    val engineAlive = ui.state is EngineState.Ready ||
        ui.state is EngineState.Analyzing ||
        ui.state is EngineState.Searching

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

        // ---- 引擎状态 ----
        EngineStatusRow(ui, onStart = vm::start, alive = engineAlive, busy = ui.busy)
        Spacer(Modifier.height(6.dp))

        // ---- 胜率条 ----
        WinrateBar(a.sideToMove, ui.analyze)
        Spacer(Modifier.height(6.dp))

        // ---- 棋盘（可编辑） ----
        GameBoard(
            cells = a.cells,
            lastX = -1,
            lastY = -1,
            toMove = a.sideToMove,
            showOwnership = a.showOwnership,
            showCandidates = a.showCandidates,
            analyze = ui.analyze,
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f),
            onTap = vm::onAnalysisTap,
        )
        Spacer(Modifier.height(4.dp))
        Text(
            "点空点摆子、点已有子删除；按下方「轮黑/轮白」指定行棋方，界面自动用 set_position + kata-analyze 分析当前局面。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        // ---- 摆子工具 ----
        Spacer(Modifier.height(6.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
            OutlinedButton(
                onClick = { vm.analysisSetBrush(1) },
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(horizontal = 2.dp, vertical = 4.dp),
            ) {
                Text(
                    if (a.brush == 1) "● 黑子 ✓" else "● 黑子",
                    fontSize = 12.sp,
                    maxLines = 1,
                    fontWeight = if (a.brush == 1) FontWeight.Bold else FontWeight.Normal,
                )
            }
            OutlinedButton(
                onClick = { vm.analysisSetBrush(2) },
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(horizontal = 2.dp, vertical = 4.dp),
            ) {
                Text(
                    if (a.brush == 2) "○ 白子 ✓" else "○ 白子",
                    fontSize = 12.sp,
                    maxLines = 1,
                    fontWeight = if (a.brush == 2) FontWeight.Bold else FontWeight.Normal,
                )
            }
            OutlinedButton(
                onClick = vm::analysisUndo,
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(horizontal = 2.dp, vertical = 4.dp),
            ) { Text("撤销", fontSize = 12.sp, maxLines = 1) }
            OutlinedButton(
                onClick = vm::analysisClear,
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(horizontal = 2.dp, vertical = 4.dp),
            ) { Text("清空", fontSize = 12.sp, maxLines = 1) }
        }

        // ---- 行棋方 + 开关 ----
        Spacer(Modifier.height(4.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
            OutlinedButton(
                onClick = { vm.analysisSetSide(1) },
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(horizontal = 2.dp, vertical = 4.dp),
            ) {
                Text(
                    if (a.sideToMove == 1) "轮黑行棋 ✓" else "轮黑行棋",
                    fontSize = 12.sp,
                    maxLines = 1,
                    fontWeight = if (a.sideToMove == 1) FontWeight.Bold else FontWeight.Normal,
                )
            }
            OutlinedButton(
                onClick = { vm.analysisSetSide(2) },
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(horizontal = 2.dp, vertical = 4.dp),
            ) {
                Text(
                    if (a.sideToMove == 2) "轮白行棋 ✓" else "轮白行棋",
                    fontSize = 12.sp,
                    maxLines = 1,
                    fontWeight = if (a.sideToMove == 2) FontWeight.Bold else FontWeight.Normal,
                )
            }
        }
        Spacer(Modifier.height(4.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
            OutlinedButton(
                onClick = vm::analysisToggleAnalyze,
                enabled = engineAlive,
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(horizontal = 2.dp, vertical = 4.dp),
            ) { Text(if (a.analyzeOn) "分析:开" else "分析:关", fontSize = 12.sp, maxLines = 1) }
            OutlinedButton(
                onClick = vm::analysisToggleOwnership,
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(horizontal = 2.dp, vertical = 4.dp),
            ) { Text(if (a.showOwnership) "形势:开" else "形势:关", fontSize = 12.sp, maxLines = 1) }
            OutlinedButton(
                onClick = vm::analysisToggleCandidates,
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(horizontal = 2.dp, vertical = 4.dp),
            ) { Text(if (a.showCandidates) "候选:开" else "候选:关", fontSize = 12.sp, maxLines = 1) }
        }

        // ---- 最佳点 / 候选 ----
        Spacer(Modifier.height(6.dp))
        AnalyzeSummary(ui.analyze, a.sideToMove, a.analyzeOn)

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
