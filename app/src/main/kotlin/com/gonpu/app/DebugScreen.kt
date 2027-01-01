package com.gonpu.app

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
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
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.gonpu.engine.EngineState
import java.util.Locale

/**
 * M0 调试页（仅调试用途的单一长页面，对应 docs/TECH-M0-EngineGateway.md §16）：
 * 顶部状态/耗时、模型与参数、操作按钮、任意 GTP 命令、分析帧摘要、GTP 记录、引擎日志、诊断报告。
 */
@Composable
fun DebugScreen(vm: DebugViewModel) {
    val ui by vm.ui.collectAsState()
    var command by remember { mutableStateOf("") }
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current

    // 进入调试页签：暂停分析/对弈流，手工 GTP 命令不会被占用的事务挡住
    LaunchedEffect(Unit) { vm.onDebugTabEnter() }

    // SAF 导入模型（无需存储权限，任何目录都能选；选完复制进私有目录）
    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris -> vm.importModel(uris) }

    // SAF 导入运行库文件（从 PC 解压的 runtime.7z 里多选 .so / .cat）
    val runtimeLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris -> vm.importRuntime(uris) }

    // SAF 目录授权：选一次文件夹（如解压出的 runtime/ 或 Download/），递归导入
    val runtimeTreeLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree(),
    ) { uri -> if (uri != null) vm.importRuntimeTree(uri) }

    // 旧系统（Android 10–12）若模型放在 /sdcard 自由目录，需要存储权限；13+ 用 SAF 即可
    var storageMsg by remember { mutableStateOf("") }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        storageMsg = if (granted) "已授予存储权限" else "未授予；请改用「选择模型文件」从任意目录导入"
        vm.onStorageHint(storageMsg)
    }
    val askStorage: () -> Unit = {
        if (Build.VERSION.SDK_INT <= 32) {
            val granted = ContextCompat.checkSelfPermission(
                context, Manifest.permission.READ_EXTERNAL_STORAGE,
            ) == PackageManager.PERMISSION_GRANTED
            if (granted) {
                storageMsg = "已拥有存储权限"
                vm.onStorageHint(storageMsg)
            } else {
                permissionLauncher.launch(Manifest.permission.READ_EXTERNAL_STORAGE)
            }
        } else {
            storageMsg = "Android 13+ 使用「选择模型文件」即可，无需存储权限"
            vm.onStorageHint(storageMsg)
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.systemBars)
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("GoNPU", fontWeight = FontWeight.Bold, fontSize = 22.sp)
            Spacer(Modifier.width(8.dp))
            Text("M0 调试页 · ${BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.bodySmall)
        }
        Spacer(Modifier.height(8.dp))

        StatusCard(ui)
        Spacer(Modifier.height(8.dp))

        ui.lastCrash?.let { crash ->
            Card(
                Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
            ) {
                Column(Modifier.padding(12.dp)) {
                    Text("上次崩溃记录（应用闪退时自动保存）", fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                    Spacer(Modifier.height(4.dp))
                    SelectionContainer {
                        Text(
                            crash.take(2500) + if (crash.length > 2500) "\n…（完整内容在 files/logs/last_crash.txt）" else "",
                            fontFamily = FontFamily.Monospace,
                            fontSize = 10.sp,
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        TextButton(onClick = { clipboard.setText(AnnotatedString(crash)) }) { Text("复制", fontSize = 12.sp) }
                        TextButton(onClick = vm::clearLastCrash) { Text("清除", fontSize = 12.sp) }
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
        }

        ModelCard(
            ui, vm,
            onPickFiles = { importLauncher.launch(arrayOf("*/*")) },
            onAskStorage = askStorage,
            onImportRuntimeFolder = { runtimeTreeLauncher.launch(null) },
            onImportRuntime = { runtimeLauncher.launch(arrayOf("*/*")) },
        )
        Spacer(Modifier.height(8.dp))

        ActionsCard(ui, vm, command, { command = it }, { vm.sendCommand(command); command = "" })
        Spacer(Modifier.height(8.dp))

        AnalyzeCard(ui)
        Spacer(Modifier.height(8.dp))

        GtpLogCard(ui)
        Spacer(Modifier.height(8.dp))

        EngineLogCard(ui)
        Spacer(Modifier.height(24.dp))
    }

    ui.diagnostics?.let { text ->
        AlertDialog(
            onDismissRequest = vm::dismissDiagnostics,
            title = { Text("诊断报告") },
            text = {
                Box(
                    Modifier
                        .heightIn(max = 420.dp)
                        .verticalScroll(rememberScrollState()),
                ) {
                    SelectionContainer {
                        Text(text, fontFamily = FontFamily.Monospace, fontSize = 11.sp)
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    clipboard.setText(AnnotatedString(text))
                    vm.dismissDiagnostics()
                }) { Text("复制并关闭") }
            },
            dismissButton = {
                TextButton(onClick = vm::dismissDiagnostics) { Text("关闭") }
            },
        )
    }
}

// -------------------------------------------------------------------- 状态卡

@Composable
private fun StatusCard(ui: DebugUiState) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp)) {
            Text("状态: ${ui.state}", fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
            Spacer(Modifier.height(2.dp))
            Text(
                "PID: ${if (ui.pid >= 0) ui.pid.toString() else "—"} · ${ui.socSummary}",
                style = MaterialTheme.typography.bodySmall,
            )

            val st = ui.state
            if (st is EngineState.Launching || st is EngineState.Warming) {
                Spacer(Modifier.height(4.dp))
                Text(
                    "模型加载中… 已等待 ${ui.elapsedSec}s",
                    color = MaterialTheme.colorScheme.tertiary,
                    fontSize = 12.sp,
                )
                if (ui.elapsedSec >= 15) {
                    Text(
                        "首次加载 NPU 模型通常需要 1–2 分钟，请耐心等待（日志见下方）。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.tertiary,
                    )
                }
            }
            if (st is EngineState.Failed) {
                Spacer(Modifier.height(4.dp))
                Text(
                    "失败原因: ${st.kind} — ${st.detail}",
                    color = MaterialTheme.colorScheme.error,
                    fontSize = 12.sp,
                )
                if (ui.failureHint.isNotEmpty()) {
                    Text(
                        "提示: ${ui.failureHint}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.tertiary,
                    )
                }
                Text(
                    "排查：看下方引擎日志，或点「导出诊断」生成报告。",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}

// -------------------------------------------------------------------- 模型与参数

@Composable
private fun ModelCard(
    ui: DebugUiState,
    vm: DebugViewModel,
    onPickFiles: () -> Unit,
    onAskStorage: () -> Unit,
    onImportRuntimeFolder: () -> Unit,
    onImportRuntime: () -> Unit,
) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp)) {
            Text("模型与参数", fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
            Spacer(Modifier.height(4.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedButton(
                    onClick = onPickFiles,
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 4.dp),
                ) { Text("选择模型文件(可多选)", fontSize = 11.sp, maxLines = 1, softWrap = false) }
                OutlinedButton(
                    onClick = onAskStorage,
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 4.dp),
                ) { Text("申请存储权限", fontSize = 11.sp, maxLines = 1, softWrap = false) }
            }
            if (ui.storageHint.isNotEmpty()) {
                Text(ui.storageHint, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.secondary)
            }
            Spacer(Modifier.height(4.dp))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedButton(
                    onClick = onImportRuntimeFolder,
                    enabled = !ui.runtimeBusy,
                    modifier = Modifier.weight(1.15f),
                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 4.dp),
                ) { Text("选文件夹导入运行库", fontSize = 11.sp, maxLines = 1, softWrap = false) }
                OutlinedButton(
                    onClick = onImportRuntime,
                    enabled = !ui.runtimeBusy,
                    modifier = Modifier.weight(0.85f),
                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 4.dp),
                ) { Text("选文件(多选)", fontSize = 11.sp, maxLines = 1, softWrap = false) }
            }
            Text(
                ui.runtimeStatus.ifEmpty { "运行库状态未知" },
                style = MaterialTheme.typography.bodySmall,
                color = if (ui.runtimeStatus.startsWith("运行库: 就绪"))
                    MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.tertiary,
            )
            Text(
                "用法：把 runtime.7z 在 PC 上解压，整个 runtime 文件夹传到手机；点「选文件夹导入运行库」，选 runtime（或它的上级目录）并在系统弹窗里允许访问即可，自动递归导入 lib/arm64-v8a 与 hexagon/vNN（按 ELF 架构归位，同大小文件跳过）。也可点「选文件」手动多选。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.tertiary,
            )
            Spacer(Modifier.height(6.dp))
            OutlinedTextField(
                value = ui.modelPath,
                onValueChange = vm::onModelPathChange,
                label = { Text("模型路径（.bin.gz；同目录同名 .dlc / .tflite）", fontSize = 11.sp) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                textStyle = LocalTextStyle.current.copy(fontSize = 12.sp),
            )
            Spacer(Modifier.height(4.dp))
            val summaryIsBad = ui.modelSummary.startsWith("校验失败") || ui.modelSummary.contains("不可运行")
            Text(
                ui.modelSummary.ifEmpty { "—" },
                style = MaterialTheme.typography.bodySmall,
                color = if (summaryIsBad) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.secondary,
            )
            Spacer(Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Switch(checked = ui.forceMaxNn, onCheckedChange = vm::onForceMaxNnChange)
                Spacer(Modifier.width(6.dp))
                Text("gtpForceMaxNNSize", style = MaterialTheme.typography.bodySmall)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Switch(checked = ui.fastTimeouts, onCheckedChange = vm::onFastTimeoutsChange)
                Spacer(Modifier.width(6.dp))
                Text("缩短超时（调试：启动 15s / 命令 3s）", style = MaterialTheme.typography.bodySmall)
            }
            OutlinedTextField(
                value = ui.humanProfile,
                onValueChange = vm::onHumanProfileChange,
                label = { Text("humanSLProfile（humanv0 必填，如 rank_1d）", fontSize = 11.sp) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                textStyle = LocalTextStyle.current.copy(fontSize = 12.sp),
            )
        }
    }
}

// -------------------------------------------------------------------- 操作

@Composable
private fun ActionsCard(
    ui: DebugUiState,
    vm: DebugViewModel,
    command: String,
    onCommandChange: (String) -> Unit,
    onSend: () -> Unit,
) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp)) {
            Text("操作", fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
            Spacer(Modifier.height(4.dp))

            ActionRow(listOf("启动" to vm::start, "停止" to vm::stop, "杀进程(-9)" to vm::killEngine))
            ActionRow(
                listOf(
                    "name/version" to vm::nameVersion,
                    "新局(19)" to vm::newGame,
                    "落子 B D4" to vm::playD4,
                ),
            )
            ActionRow(
                listOf(
                    "撤销" to vm::undo,
                    "开始分析" to vm::startAnalyze,
                    "停止分析" to vm::cancelStream,
                ),
            )
            ActionRow(
                listOf(
                    "AI 想一手" to vm::searchOneMove,
                    "取消思考" to vm::cancelStream,
                    "导出诊断" to vm::exportDiagnostics,
                ),
            )

            Spacer(Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = command,
                    onValueChange = onCommandChange,
                    label = { Text("任意 GTP 命令（普通请求）", fontSize = 11.sp) },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                    textStyle = LocalTextStyle.current.copy(fontSize = 12.sp),
                )
                Spacer(Modifier.width(8.dp))
                Button(
                    onClick = onSend,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                ) { Text("发送", fontSize = 12.sp) }
            }
            Spacer(Modifier.height(6.dp))
            Text("最近响应:", style = MaterialTheme.typography.bodySmall)
            SelectionContainer {
                Text(
                    ui.lastGtpResponse.ifEmpty { "—" },
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.sp,
                )
            }
        }
    }
}

@Composable
private fun ActionRow(buttons: List<Pair<String, () -> Unit>>) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        buttons.forEach { (label, action) ->
            OutlinedButton(
                onClick = action,
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 4.dp),
            ) {
                Text(label, fontSize = 11.sp, maxLines = 1, softWrap = false)
            }
        }
    }
}

// -------------------------------------------------------------------- 分析输出

@Composable
private fun AnalyzeCard(ui: DebugUiState) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp)) {
            Text("分析输出", fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
            Spacer(Modifier.height(2.dp))
            Text(
                "帧数: ${ui.analyzeFrames} · 分析结束: ${ui.lastAnalyzeEnd.ifEmpty { "—" }}",
                style = MaterialTheme.typography.bodySmall,
            )
            Text(
                "AI 思考结果: ${ui.lastTerminal.ifEmpty { "—" }}",
                style = MaterialTheme.typography.bodySmall,
            )
            val snap = ui.analyze
            if (snap == null) {
                Spacer(Modifier.height(4.dp))
                Text("（尚未收到分析帧）", style = MaterialTheme.typography.bodySmall)
            } else {
                Spacer(Modifier.height(4.dp))
                SelectionContainer {
                    Column {
                        Text(
                            "root: visits=${snap.rootVisits ?: "—"} winrate=${pct(snap.rootWinrate)} " +
                                "scoreLead=${num(snap.rootScoreLead)}",
                            fontFamily = FontFamily.Monospace,
                            fontSize = 12.sp,
                        )
                        snap.moves.take(3).forEach { m ->
                            Text(
                                "${m.order ?: "-"} ${m.move} visits=${m.visits ?: "-"} " +
                                    "wr=${pct(m.winrate)} lead=${num(m.scoreLead)} " +
                                    "pv=${m.pv.take(4).joinToString(" ")}",
                                fontFamily = FontFamily.Monospace,
                                fontSize = 11.sp,
                            )
                        }
                        snap.ownership?.let { own ->
                            Text(
                                "ownership[0..4]: ${own.take(5).joinToString(" ") { String.format(Locale.US, "%.3f", it) }} " +
                                    "… (len=${own.size})",
                                fontFamily = FontFamily.Monospace,
                                fontSize = 11.sp,
                            )
                        }
                    }
                }
            }
        }
    }
}

// -------------------------------------------------------------------- 日志

@Composable
private fun GtpLogCard(ui: DebugUiState) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp)) {
            Text("GTP 记录（最近 ${ui.gtpLog.size} 条）", fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
            if (ui.gtpLog.isEmpty()) {
                Text("—", style = MaterialTheme.typography.bodySmall)
            } else {
                Spacer(Modifier.height(4.dp))
                SelectionContainer {
                    Column {
                        ui.gtpLog.forEach { line ->
                            Text(line, fontFamily = FontFamily.Monospace, fontSize = 11.sp)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun EngineLogCard(ui: DebugUiState) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp)) {
            Text("引擎日志（最近 ${ui.engineLogs.size} 条）", fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
            if (ui.engineLogs.isEmpty()) {
                Text("—", style = MaterialTheme.typography.bodySmall)
            } else {
                Spacer(Modifier.height(4.dp))
                SelectionContainer {
                    Column {
                        ui.engineLogs.asReversed().forEach { line ->
                            Text(line, fontFamily = FontFamily.Monospace, fontSize = 11.sp)
                        }
                    }
                }
            }
        }
    }
}

// -------------------------------------------------------------------- 小工具

private fun pct(v: Float?): String =
    if (v == null) "—" else String.format(Locale.US, "%.1f%%", v * 100f)

private fun num(v: Float?): String =
    if (v == null) "—" else String.format(Locale.US, "%.2f", v)
