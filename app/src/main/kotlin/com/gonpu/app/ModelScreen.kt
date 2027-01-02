package com.gonpu.app

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.gonpu.engine.EngineState

/**
 * 「模型」页：模型包列表（后端/存根/可运行/大小）、设为默认（持久化）、自动调优（genconfig）、
 * 导入、删除，以及 HumanSL 人味模型（humanv0）的 humanSLProfile 段位选择。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ModelScreen(vm: DebugViewModel) {
    val ui by vm.ui.collectAsState()
    val models by vm.models.collectAsState()
    val scroll = rememberScrollState()
    var deleteTarget by remember { mutableStateOf<ModelEntry?>(null) }
    var tuneTarget by remember { mutableStateOf<ModelEntry?>(null) }
    var viewCfg by remember { mutableStateOf<Pair<String, String>?>(null) }
    var profileMenu by remember { mutableStateOf(false) }

    val engineAlive = ui.state is EngineState.Ready ||
        ui.state is EngineState.Analyzing ||
        ui.state is EngineState.Searching

    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris -> if (uris.isNotEmpty()) vm.importModel(uris) }

    LaunchedEffect(Unit) { vm.refreshModels() }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scroll)
            .padding(horizontal = 10.dp, vertical = 8.dp),
    ) {
        Text("模型管理", fontSize = 18.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(6.dp))

        EngineStatusRow(ui = ui, onStart = vm::start, alive = engineAlive, busy = ui.busy)
        Spacer(Modifier.height(6.dp))

        // ---- 当前模型 ----
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(10.dp)) {
                Text("当前模型", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(2.dp))
                Text(
                    ui.modelPath.ifBlank { "（未选择）" },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    ui.modelSummary.ifEmpty { "—" },
                    style = MaterialTheme.typography.bodySmall,
                    color = if (ui.modelSummary.contains("不可运行") || ui.modelSummary.startsWith("校验失败"))
                        MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.secondary,
                )
                if (engineAlive) {
                    Text(
                        "切换/调优模型后需重新启动引擎生效",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.tertiary,
                    )
                }
            }
        }
        Spacer(Modifier.height(6.dp))

        // ---- 调优（genconfig）状态 ----
        if (ui.tuningRunning || ui.tuningMessage.isNotEmpty() || ui.tuningLog.isNotEmpty()) {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            if (ui.tuningRunning) "正在调优 ${ui.tuningModel}…" else "模型调优",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.weight(1f),
                        )
                        if (ui.tuningRunning) {
                            TextButton(
                                onClick = vm::cancelTune,
                                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                            ) { Text("取消", fontSize = 11.sp, color = MaterialTheme.colorScheme.error) }
                        }
                    }
                    if (ui.tuningRunning) {
                        Spacer(Modifier.height(4.dp))
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                        Spacer(Modifier.height(2.dp))
                        Text(
                            "调用引擎自带 genconfig（可能需数分钟，期间请勿使用引擎）",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (ui.tuningMessage.isNotEmpty()) {
                        Spacer(Modifier.height(3.dp))
                        val failed = ui.tuningMessage.startsWith("调优失败") || ui.tuningMessage.startsWith("调优异常") ||
                            ui.tuningMessage.startsWith("调优需要") || ui.tuningMessage.startsWith("模型文件")
                        Text(
                            ui.tuningMessage,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.secondary,
                        )
                    }
                    if (ui.tuningLog.isNotEmpty()) {
                        Spacer(Modifier.height(4.dp))
                        val logScroll = rememberScrollState()
                        LaunchedEffect(ui.tuningLog.length) {
                            logScroll.scrollTo(logScroll.maxValue)
                        }
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .height(110.dp)
                                .clip(RoundedCornerShape(4.dp))
                                .background(Color(0xFF111111))
                                .verticalScroll(logScroll)
                                .padding(6.dp),
                        ) {
                            Text(
                                ui.tuningLog.takeLast(4000),
                                fontSize = 9.sp,
                                fontFamily = FontFamily.Monospace,
                                color = Color(0xFFCCCCCC),
                                lineHeight = 12.sp,
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(6.dp))
        }

        // ---- HumanSL 人味模型 ----
        if (ui.requiresHumanProfile) {
            Card(
                Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
            ) {
                Column(Modifier.padding(10.dp)) {
                    Text("HumanSL 人味模型（humanv0）", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(2.dp))
                    Text(
                        "该模型必须指定 humanSLProfile（模仿的棋手段位/年代），否则引擎会拒绝启动。",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Spacer(Modifier.height(4.dp))
                    Box {
                        Button(
                            onClick = { profileMenu = true },
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                        ) {
                            Text("人味段位: ${ui.humanProfile.ifBlank { "未选择" }} ▾", fontSize = 13.sp)
                        }
                        DropdownMenu(expanded = profileMenu, onDismissRequest = { profileMenu = false }) {
                            for (p in HUMAN_PROFILES) {
                                DropdownMenuItem(
                                    text = { Text(if (p == ui.humanProfile) "$p ✓" else p) },
                                    onClick = {
                                        vm.onHumanProfileChange(p)
                                        profileMenu = false
                                    },
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(2.dp))
                    Text(
                        "rank_* = 现代棋风（AlphaGo 之后）；preaz_* = AlphaZero 之前棋风；段位 20k ~ 9d。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (ui.humanProfile.isNotBlank()) {
                        Text(
                            "当前已选 ${ui.humanProfile}：重启引擎后生效（写入 gtp.cfg 的 humanSLProfile）。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            Spacer(Modifier.height(6.dp))
        }

        // ---- 操作 ----
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
            OutlinedButton(
                onClick = { importLauncher.launch(arrayOf("*/*")) },
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 4.dp),
            ) { Text("导入模型文件(可多选)", fontSize = 12.sp, maxLines = 1) }
            OutlinedButton(
                onClick = vm::refreshModels,
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 4.dp),
            ) { Text("刷新列表", fontSize = 12.sp, maxLines = 1) }
        }
        if (ui.storageHint.isNotEmpty()) {
            Spacer(Modifier.height(2.dp))
            Text(
                ui.storageHint,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.secondary,
            )
        }

        // ---- 模型列表 ----
        Spacer(Modifier.height(8.dp))
        Text("已发现模型（${models.size}）", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        if (models.isEmpty()) {
            Spacer(Modifier.height(4.dp))
            Text(
                "还没有模型。把 .bin.gz 存根与同名 .dlc / .tflite 一起导入（可多选）；HumanSL 模型导入 b18c384nbt-humanv0.bin.gz 与同名 .dlc。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.height(4.dp))
        for (m in models) {
            Card(
                Modifier
                    .fillMaxWidth()
                    .padding(vertical = 3.dp),
            ) {
                Column(Modifier.padding(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            m.baseName,
                            fontSize = 12.sp,
                            fontWeight = if (m.isDefault || m.isCurrent) FontWeight.Bold else FontWeight.Normal,
                            modifier = Modifier.weight(1f),
                            maxLines = 2,
                        )
                        if (m.isDefault) {
                            Text(
                                "默认",
                                fontSize = 10.sp,
                                color = MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(start = 4.dp),
                            )
                        }
                        if (m.isCurrent && !m.isDefault) {
                            Text(
                                "当前",
                                fontSize = 10.sp,
                                color = MaterialTheme.colorScheme.secondary,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(start = 4.dp),
                            )
                        }
                    }
                    Text(
                        m.summary,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (m.runnable) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
                    )
                    Text(
                        if (m.hasTuned) m.tunedSummary else "未调优（使用默认性能配置）",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (m.hasTuned) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(4.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        OutlinedButton(
                            onClick = { vm.setDefaultModel(m.stubPath) },
                            enabled = !m.isDefault,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                        ) { Text(if (m.isDefault) "已是默认" else "设为默认", fontSize = 11.sp) }
                        OutlinedButton(
                            onClick = { tuneTarget = m },
                            enabled = m.runnable && !ui.tuningRunning && !engineAlive,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                        ) { Text("自动调优", fontSize = 11.sp) }
                        if (m.hasTuned) {
                            OutlinedButton(
                                onClick = {
                                    vm.tunedCfgText(m.baseName)?.let { viewCfg = m.baseName to it }
                                },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                            ) { Text("查看 cfg", fontSize = 11.sp) }
                            OutlinedButton(
                                onClick = { vm.clearTunedCfg(m.baseName) },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                            ) { Text("清除调优", fontSize = 11.sp) }
                        }
                        OutlinedButton(
                            onClick = { deleteTarget = m },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                        ) { Text("删除", fontSize = 11.sp, color = MaterialTheme.colorScheme.error) }
                    }
                    if (engineAlive && m.runnable) {
                        Text(
                            "自动调优需先停止引擎（同一时间只能有一个进程使用 NPU）",
                            fontSize = 10.sp,
                            color = MaterialTheme.colorScheme.tertiary,
                        )
                    }
                }
            }
        }

        Spacer(Modifier.height(8.dp))
        Text(
            "说明：模型放在 App 私有目录 files/models（导入时自动复制）；「设为默认」会持久保存，下次打开 App 自动选中并用它启动引擎。" +
                "「自动调优」调用引擎自带 genconfig 做性能基准，为每个模型单独保存一份 cfg（files/tuned/<模型>.cfg），启动时自动合并；" +
                "清除调优即恢复默认性能配置。切换/导入后请在「调试」页或上方「启动引擎」重新加载；HumanSL 需先选段位再启动。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.tertiary,
        )
        Spacer(Modifier.height(8.dp))
    }

    deleteTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text("删除模型") },
            text = { Text("将删除 ${target.baseName} 及其同名 .dlc / .tflite / 缓存文件与调优 cfg，不可恢复。") },
            confirmButton = {
                TextButton(onClick = {
                    vm.deleteModel(target.baseName, target.stubPath)
                    deleteTarget = null
                }) { Text("删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { deleteTarget = null }) { Text("取消") }
            },
        )
    }

    tuneTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { tuneTarget = null },
            title = { Text("自动调优 ${target.baseName}", fontSize = 15.sp) },
            text = {
                Text(
                    "将调用引擎自带 genconfig 做性能基准（30 visits）并生成该模型专属 cfg，可能需数分钟；" +
                        "期间会占用 NPU，请勿使用引擎。\n\n" +
                        "调优结果保存在 files/tuned/<模型>.cfg，下次启动该模型时自动合并（日志/规则等运行参数仍由 App 接管）。",
                    fontSize = 13.sp,
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    tuneTarget = null
                    vm.tuneModel(target.baseName, target.stubPath)
                }) { Text("开始调优") }
            },
            dismissButton = {
                TextButton(onClick = { tuneTarget = null }) { Text("取消") }
            },
        )
    }

    viewCfg?.let { (base, text) ->
        AlertDialog(
            onDismissRequest = { viewCfg = null },
            title = { Text("$base · 调优结果 cfg", fontSize = 14.sp) },
            text = {
                Box(
                    Modifier
                        .heightIn(max = 360.dp)
                        .verticalScroll(rememberScrollState()),
                ) {
                    SelectionContainer {
                        Text(
                            text.take(16000) + if (text.length > 16000) "\n…（其余略）" else "",
                            fontSize = 9.sp,
                            fontFamily = FontFamily.Monospace,
                            lineHeight = 12.sp,
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { viewCfg = null }) { Text("关闭") }
            },
        )
    }
}

private val HUMAN_PROFILES: List<String> = run {
    val ranks = (20 downTo 1).map { "${it}k" } + (1..9).map { "${it}d" }
    ranks.flatMap { listOf("rank_$it", "preaz_$it") }
}
