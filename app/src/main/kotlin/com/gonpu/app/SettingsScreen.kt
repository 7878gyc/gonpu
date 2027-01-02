package com.gonpu.app

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
import java.util.Locale

/**
 * 「设置」页（PRD §5.7）：对局 / 分析 / 性能 / 引擎 / 入口 / 关于。
 * 修改即时持久化；标注「新局生效」「重启引擎生效」的项分别在下一次开局/启动时应用。
 */
@Composable
fun SettingsScreen(vm: DebugViewModel, onOpenModels: () -> Unit, onOpenDebug: () -> Unit) {
    val s by vm.settings.collectAsState()
    val scroll = rememberScrollState()
    var confirmReset by remember { mutableStateOf(false) }
    var catalogUrlDraft by remember(s.catalogUrl) { mutableStateOf(s.catalogUrl) }
    var mirrorDraft by remember(s.mirrorPrefix) { mutableStateOf(s.mirrorPrefix) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scroll)
            .padding(horizontal = 10.dp, vertical = 8.dp),
    ) {
        Text("设置", fontSize = 18.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(3.dp))
        Text(
            "对局项在下次「新局」生效；性能/引擎项在下次启动引擎时写入 cfg；分析项下次分析生效。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(6.dp))

        SettingsCard("对弈") {
            StepperRow(
                label = "贴目",
                value = String.format(Locale.US, "%.1f", s.komi),
                note = "新局生效（0.5–15.5）",
                onMinus = { vm.updateSettings(s.copy(komi = s.komi - 0.5)) },
                onPlus = { vm.updateSettings(s.copy(komi = s.komi + 0.5)) },
            )
            OptionRow(
                label = "规则",
                options = listOf("Chinese" to "中国", "Japanese" to "日本", "AGA" to "AGA", "NewZealand" to "新西兰"),
                selected = s.rules,
                onSelect = { vm.updateSettings(s.copy(rules = it)) },
                note = "新局生效",
            )
            OptionRow(
                label = "玩家执子",
                options = listOf("1" to "执黑", "2" to "执白"),
                selected = s.playerColor.toString(),
                onSelect = { vm.updateSettings(s.copy(playerColor = it.toInt())) },
                note = "新局生效（执白时 AI 执黑先行）",
            )
            StepperRow(
                label = "让子",
                value = "${s.handicap}",
                note = "新局生效（黑方摆子、白先）",
                onMinus = { vm.updateSettings(s.copy(handicap = s.handicap - 1)) },
                onPlus = { vm.updateSettings(s.copy(handicap = s.handicap + 1)) },
            )
            OptionRow(
                label = "对局模式",
                options = listOf("false" to "人机对弈", "true" to "双人本地"),
                selected = s.twoPlayer.toString(),
                onSelect = { vm.updateSettings(s.copy(twoPlayer = it == "true")) },
                note = "新局生效",
            )
            OptionRow(
                label = "AI 强度方式",
                options = listOf("time" to "时间档", "visits" to "访问数档"),
                selected = s.aiMode,
                onSelect = { vm.updateSettings(s.copy(aiMode = it)) },
            )
            if (s.aiMode == "time") {
                OptionRow(
                    label = "每步时间",
                    options = listOf("3", "5", "10", "20", "30").map { it to "${it}s" },
                    selected = s.aiSeconds.toString(),
                    onSelect = { vm.updateSettings(s.copy(aiSeconds = it.toInt())) },
                    note = "kata-time_settings absolute",
                )
            } else {
                OptionRow(
                    label = "每步访问数",
                    options = listOf("300", "1000", "3000", "10000").map {
                        it to if (it == "1000") "1k" else it
                    },
                    selected = s.aiVisits.toString(),
                    onSelect = { vm.updateSettings(s.copy(aiVisits = it.toInt())) },
                    note = "kata-set-param maxVisits",
                )
            }
        }

        SettingsCard("分析") {
            OptionRow(
                label = "刷新间隔",
                options = AppSettings.INTERVALS_MS.map { it.toString() to "${it}ms" },
                selected = s.analyzeIntervalMs.toString(),
                onSelect = { vm.updateSettings(s.copy(analyzeIntervalMs = it.toInt())) },
                note = "下次分析生效（interval 厘秒）",
            )
            OptionRow(
                label = "候选点数量",
                options = listOf("3", "5", "8", "10", "15").map { it to it },
                selected = s.candidateCount.toString(),
                onSelect = { vm.updateSettings(s.copy(candidateCount = it.toInt())) },
                note = "棋盘/变化图显示数量",
            )
            OptionRow(
                label = "显示形势（默认）",
                options = listOf("false" to "关", "true" to "开"),
                selected = s.showOwnership.toString(),
                onSelect = { vm.updateSettings(s.copy(showOwnership = it == "true")) },
                note = "ownership 叠加",
            )
            OptionRow(
                label = "PV 长度",
                options = listOf("5", "10", "15", "20").map { it to it },
                selected = s.pvLength.toString(),
                onSelect = { vm.updateSettings(s.copy(pvLength = it.toInt())) },
                note = "写入 cfg analysisPVLen · 重启引擎生效",
            )
        }

        SettingsCard("性能（重启引擎生效）") {
            OptionRow(
                label = "搜索线程",
                options = listOf("1", "2", "4", "6", "8").map { it to it },
                selected = s.threads.toString(),
                onSelect = { vm.updateSettings(s.copy(threads = it.toInt())) },
                note = "线程多发热/耗电大",
            )
            OptionRow(
                label = "NN cache 项数",
                options = listOf("16", "17", "18", "19", "20").map { it to "2^$it" },
                selected = s.nnCachePow.toString(),
                onSelect = { vm.updateSettings(s.copy(nnCachePow = it.toInt())) },
                note = "低内存设备可调小",
            )
            OptionRow(
                label = "Pondering",
                options = listOf("false" to "关", "true" to "开"),
                selected = s.pondering.toString(),
                onSelect = { vm.updateSettings(s.copy(pondering = it == "true")) },
                note = "AI 在玩家回合继续思考，更流畅但更耗电",
            )
        }

        SettingsCard("引擎") {
            OptionRow(
                label = "首次加载超时",
                options = listOf("120", "180", "300", "480", "600").map { it to "${it}s" },
                selected = s.firstLoadTimeoutSec.toString(),
                onSelect = { vm.updateSettings(s.copy(firstLoadTimeoutSec = it.toInt())) },
                note = "下次启动生效（HTP 首次编译可能 1–2 分钟）",
            )
            OptionRow(
                label = "日志显示级别",
                options = listOf("ERROR", "WARN", "INFO", "ALL").map { it to it },
                selected = s.logLevel,
                onSelect = { vm.updateSettings(s.copy(logLevel = it)) },
                note = "仅调试页显示过滤，不改引擎",
            )
        }

        SettingsCard("模型目录与下载（PRD §5.2.3）") {
            Text(
                "目录与文件下载都支持镜像前缀（替换地址的 scheme://host）。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(6.dp))
            OutlinedTextField(
                value = catalogUrlDraft,
                onValueChange = { catalogUrlDraft = it },
                label = { Text("模型目录地址（models.json）", fontSize = 11.sp) },
                textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(4.dp))
            OutlinedTextField(
                value = mirrorDraft,
                onValueChange = { mirrorDraft = it },
                label = { Text("镜像前缀（可空，如 https://mirror.example.com/gh/）", fontSize = 11.sp) },
                textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedButton(
                    onClick = {
                        vm.updateSettings(s.copy(catalogUrl = catalogUrlDraft.trim(), mirrorPrefix = mirrorDraft.trim()))
                    },
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(vertical = 4.dp),
                ) { Text("保存", fontSize = 12.sp) }
                OutlinedButton(
                    onClick = {
                        vm.updateSettings(s.copy(catalogUrl = catalogUrlDraft.trim(), mirrorPrefix = mirrorDraft.trim()))
                        vm.refreshCatalog()
                    },
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(vertical = 4.dp),
                ) { Text("保存并刷新目录", fontSize = 12.sp) }
            }
        }

        SettingsCard("入口") {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedButton(
                    onClick = onOpenModels,
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 4.dp),
                ) { Text("模型库", fontSize = 12.sp) }
                OutlinedButton(
                    onClick = onOpenDebug,
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 4.dp),
                ) { Text("调试与运行库", fontSize = 12.sp) }
            }
            Spacer(Modifier.height(6.dp))
            OutlinedButton(
                onClick = { vm.startWizardOver() },
                modifier = Modifier.fillMaxWidth(),
                contentPadding = PaddingValues(vertical = 4.dp),
            ) { Text("重新运行首次启动向导", fontSize = 12.sp) }
        }
        SettingsCard("关于") {
            Text("GoNPU ${BuildConfig.VERSION_NAME}", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(2.dp))
            Text(
                "非官方应用，与 KataGo 上游无关联。\n" +
                    "KataGo © David J Wu（MIT）；KataGo NPU Android 引擎（MIT）；TensorFlow Lite（Apache-2.0）。\n" +
                    "无账号、无遥测、不自动上传数据；模型/棋谱/配置仅保存在本机私有目录。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                lineHeight = 16.sp,
            )
        }

        Spacer(Modifier.height(6.dp))
        OutlinedButton(
            onClick = { confirmReset = true },
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(vertical = 6.dp),
        ) { Text("恢复默认设置", fontSize = 12.sp) }
        Spacer(Modifier.height(12.dp))
    }

    if (confirmReset) {
        AlertDialog(
            onDismissRequest = { confirmReset = false },
            title = { Text("恢复默认设置", fontSize = 15.sp) },
            text = { Text("将把对局/分析/性能/引擎设置恢复为默认值（不影响模型、运行库、调优 cfg 与棋谱）。", fontSize = 13.sp) },
            confirmButton = {
                TextButton(onClick = {
                    confirmReset = false
                    vm.resetSettings()
                }) { Text("恢复默认") }
            },
            dismissButton = { TextButton(onClick = { confirmReset = false }) { Text("取消") } },
        )
    }
}

@Composable
private fun SettingsCard(title: String, content: @Composable ColumnScope.() -> Unit) {
    Card(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
        Column(Modifier.padding(10.dp)) {
            Text(title, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(2.dp))
            content()
        }
    }
}

@Composable
private fun StepperRow(
    label: String,
    value: String,
    note: String,
    onMinus: () -> Unit,
    onPlus: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(label, fontSize = 12.sp)
            Text(note, fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        OutlinedButton(
            onClick = onMinus,
            modifier = Modifier.height(30.dp),
            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
        ) { Text("－", fontSize = 13.sp) }
        Text(
            value,
            fontSize = 13.sp,
            fontWeight = FontWeight.Bold,
            fontFamily = FontFamily.Monospace,
            modifier = Modifier.padding(horizontal = 8.dp),
        )
        OutlinedButton(
            onClick = onPlus,
            modifier = Modifier.height(30.dp),
            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
        ) { Text("＋", fontSize = 13.sp) }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun OptionRow(
    label: String,
    options: List<Pair<String, String>>,
    selected: String,
    onSelect: (String) -> Unit,
    note: String? = null,
) {
    Column(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, fontSize = 12.sp)
            if (note != null) {
                Spacer(Modifier.width(4.dp))
                Text(note, fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Spacer(Modifier.height(3.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(5.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            for ((value, text) in options) {
                val sel = value == selected
                Text(
                    text,
                    fontSize = 11.sp,
                    fontWeight = if (sel) FontWeight.Bold else FontWeight.Normal,
                    color = if (sel) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(
                            if (sel) MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)
                            else Color(0xFF1A1A2E),
                        )
                        .border(
                            0.5.dp,
                            if (sel) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.outline.copy(alpha = 0.45f),
                            RoundedCornerShape(10.dp),
                        )
                        .clickable { onSelect(value) }
                        .padding(horizontal = 9.dp, vertical = 4.dp),
                )
            }
        }
    }
}
