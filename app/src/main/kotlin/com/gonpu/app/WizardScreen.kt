package com.gonpu.app

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val WizardAccent = Color(0xFF4A9EFF)
private val WizardAmber = Color(0xFFE8B931)
private val WizardOk = Color(0xFF4ADE80)
private val WizardErr = Color(0xFFFF6B6B)
private val WizardPanel = Color(0xFF16213E)
private val WizardBg = Color(0xFF0F0F23)

/**
 * 首次启动向导（PRD §5.1）：欢迎 → 设备检测 → 路线选择 → 模型获取 → 启动自检。
 * 左上角可随时退出（"仅浏览"模式），可在设置页重跑。
 */
@Composable
fun WizardScreen(vm: DebugViewModel, onClose: () -> Unit) {
    val w by vm.wizard.collectAsState()
    val ui by vm.ui.collectAsState()
    val catalog by vm.catalog.collectAsState()
    val downloads by vm.downloads.collectAsState()

    // 步骤 4：SAF 导入本地模型（.bin.gz + 同名加速文件）
    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris -> vm.importModel(uris) }

    Box(Modifier.fillMaxSize().background(WizardBg).imePadding()) {
        Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
            // 顶部：步骤指示 + 退出
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
            ) {
                Text(
                    "退出（仅浏览）",
                    fontSize = 11.sp,
                    color = Color(0xFF868BA7),
                    modifier = Modifier
                        .clickable { vm.finishWizard(onDone = onClose) }
                        .padding(horizontal = 4.dp, vertical = 6.dp),
                )
                Spacer(Modifier.weight(1f))
                for (i in 0..4) {
                    val active = i == w.step
                    val passed = i < w.step || w.finished
                    Box(
                        Modifier
                            .padding(horizontal = 3.dp)
                            .size(if (active) 10.dp else 8.dp)
                            .background(
                                when {
                                    active -> WizardAccent
                                    passed -> WizardOk
                                    else -> Color(0xFF2A3A5C)
                                },
                                CircleShape,
                            ),
                    )
                }
            }
            Text(
                when (w.step) {
                    0 -> "第 1 步 · 欢迎"
                    1 -> "第 2 步 · 设备检测"
                    2 -> "第 3 步 · 路线选择"
                    3 -> "第 4 步 · 获取模型"
                    else -> "第 5 步 · 启动自检"
                },
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                color = Color(0xFFE0E0E0),
                modifier = Modifier.padding(top = 10.dp),
            )

            Column(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(top = 10.dp),
            ) {
                when (w.step) {
                    0 -> WizardWelcome()
                    1 -> WizardDevice(w)
                    2 -> WizardRoutes(w, vm)
                    3 -> WizardModels(vm, catalog, downloads, w, ui, onImportClick = { importLauncher.launch(arrayOf("*/*")) })
                    else -> WizardSelfCheck(w, vm, ui)
                }
            }

            // 底部按钮
            Row(
                Modifier.fillMaxWidth().padding(vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (w.step in 1..4) {
                    OutlinedButton(
                        onClick = vm::wizardBack,
                        enabled = !w.checkRunning,
                    ) { Text("上一步", color = Color(0xFFE0E0E0)) }
                }
                Spacer(Modifier.weight(1f))
                when (w.step) {
                    0 -> {
                        OutlinedButton(onClick = { vm.finishWizard(onDone = onClose) }) {
                            Text("跳过，仅浏览", color = Color(0xFF868BA7))
                        }
                        Button(onClick = vm::wizardNext) { Text("开始配置") }
                    }
                    1 -> Button(onClick = vm::wizardNext) { Text("下一步：选路线") }
                    2 -> Button(onClick = vm::wizardNext) { Text("下一步：获取模型") }
                    3 -> Button(onClick = vm::wizardNext) { Text("下一步：自检") }
                    else -> {
                        if (w.finished) {
                            Button(onClick = { vm.finishWizard(onDone = onClose) }) { Text("完成") }
                        } else if (!w.checkRunning && w.checks.isEmpty()) {
                            Button(onClick = vm::wizardRunSelfCheck) { Text("开始自检") }
                        } else if (!w.checkRunning && w.checks.isNotEmpty()) {
                            Button(onClick = vm::wizardRunSelfCheck) { Text("重新自检") }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun WizardPanelCard(content: @Composable () -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .background(WizardPanel, RoundedCornerShape(10.dp))
            .padding(14.dp),
    ) {
        content()
    }
}

@Composable
private fun WizardWelcome() {
    WizardPanelCard {
        Text("欢迎使用 GoNPU", fontSize = 16.sp, fontWeight = FontWeight.Bold, color = Color(0xFFE0E0E0))
        Spacer(Modifier.height(6.dp))
        Text(
            "GoNPU 是 KataGo NPU 引擎的非官方 Android 图形界面。要发挥 NPU 性能，需要：\n\n" +
                "1. 一个模型包（.bin.gz 存根 + 同名 .dlc/.tflite 加速文件）；\n" +
                "2. 对应的运行库（SNPE/QNN 库，一般预装；缺失时从 runtime.7z 导入）；\n" +
                "3. 完成一次启动自检。\n\n" +
                "接下来的向导会自动检测设备、选择路线并帮你获取模型。全程约 2 分钟（不含下载与首次 NPU 编译）。",
            fontSize = 13.sp,
            color = Color(0xFFB8BCCF),
            lineHeight = 20.sp,
        )
    }
    Spacer(Modifier.height(10.dp))
    WizardPanelCard {
        Text("兼容性概要", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = WizardAccent)
        Spacer(Modifier.height(4.dp))
        Text(
            "· SoC：骁龙 8 Gen 2 (SM8550/HTP v73) 及同代/相邻代高通平台已验证\n" +
                "· 其他 SoC 会尝试通用路径，实际可用性以自检为准\n" +
                "· 专有库不随 APK 分发，缺失时按指引导入",
            fontSize = 12.sp,
            color = Color(0xFF868BA7),
            lineHeight = 18.sp,
        )
    }
}

@Composable
private fun WizardDevice(w: WizardUiState) {
    WizardPanelCard {
        Text("检测结果", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = Color(0xFFE0E0E0))
        Spacer(Modifier.height(6.dp))
        for (line in w.deviceLines) {
            val ok = line.contains("就绪") || line.contains("已导入")
            val warn = line.contains("缺") || line.contains("未导入")
            Text(
                line,
                fontSize = 12.sp,
                fontFamily = FontFamily.Monospace,
                color = when {
                    ok -> WizardOk
                    warn -> WizardAmber
                    else -> Color(0xFFB8BCCF)
                },
                lineHeight = 18.sp,
            )
        }
    }
    Spacer(Modifier.height(8.dp))
    Text(
        "检测应在 1 秒内完成；未知 SoC 按「通用」处理并继续。",
        fontSize = 11.sp,
        color = Color(0xFF868BA7),
    )
}

@Composable
private fun WizardRoutes(w: WizardUiState, vm: DebugViewModel) {
    for (r in w.routes) {
        val selected = w.selectedRoute == r.key
        val selectable = r.available || r.key == "eigen"
        Column(
            Modifier
                .fillMaxWidth()
                .padding(bottom = 8.dp)
                .background(
                    if (selected) WizardPanel else WizardPanel.copy(alpha = 0.55f),
                    RoundedCornerShape(10.dp),
                )
                .border(
                    1.dp,
                    when {
                        selected -> WizardAccent
                        r.available -> Color(0xFF2A3A5C)
                        else -> Color(0xFF3A2530)
                    },
                    RoundedCornerShape(10.dp),
                )
                .clickable(enabled = selectable) { vm.wizardSelectRoute(r.key) }
                .padding(14.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(r.title, fontSize = 14.sp, fontWeight = FontWeight.Bold, color = Color(0xFFE0E0E0))
                Spacer(Modifier.width(8.dp))
                Text(
                    when {
                        r.available -> "可用"
                        else -> "缺运行库（可先选，之后导入）"
                    },
                    fontSize = 11.sp,
                    color = if (r.available) WizardOk else WizardErr,
                )
            }
            Spacer(Modifier.height(4.dp))
            Text(r.desc, fontSize = 12.sp, color = Color(0xFFB8BCCF), lineHeight = 17.sp)
            if (r.missing.isNotEmpty()) {
                Spacer(Modifier.height(4.dp))
                Text(
                    "缺：${r.missing.joinToString()}（补齐入口在「模型」页「导入运行库」）",
                    fontSize = 11.sp,
                    color = WizardErr,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
    Text(
        "默认推荐可用且最快的路线；后续可在「设置」页更换模型与路线。",
        fontSize = 11.sp,
        color = Color(0xFF868BA7),
    )
}

@Composable
private fun WizardModels(
    vm: DebugViewModel,
    catalog: CatalogUiState,
    downloads: Map<String, DownloadTaskUi>,
    w: WizardUiState,
    ui: DebugUiState,
    onImportClick: () -> Unit,
) {
    WizardPanelCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "推荐模型（${w.selectedRoute} 路线）",
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                color = Color(0xFFE0E0E0),
            )
            Spacer(Modifier.weight(1f))
            Text(
                when {
                    catalog.fetching -> "拉取中…"
                    catalog.entries.isNotEmpty() && catalog.fromCache -> "缓存版本"
                    catalog.entries.isNotEmpty() -> "已更新 ${catalog.updatedAt}"
                    else -> "未获取"
                },
                fontSize = 10.sp,
                color = Color(0xFF868BA7),
            )
            Text(
                " 刷新",
                fontSize = 11.sp,
                color = WizardAccent,
                modifier = Modifier.clickable { vm.refreshCatalog() }.padding(2.dp),
            )
        }
        if (catalog.error.isNotEmpty()) {
            Spacer(Modifier.height(4.dp))
            Text(catalog.error, fontSize = 11.sp, color = WizardErr)
            Text(
                "可重试，或改用下方「导入本地模型」；已安装模型不受影响。",
                fontSize = 11.sp,
                color = Color(0xFF868BA7),
            )
        }
        Spacer(Modifier.height(8.dp))
        val filtered = catalog.entries.filter {
            it.model.backend == w.selectedRoute || w.selectedRoute == "eigen"
        }
        if (w.selectedRoute == "eigen") {
            Text(
                "Eigen 路线需自行导入真权重 .bin.gz（下方按钮），目录中无对应模型。",
                fontSize = 12.sp,
                color = Color(0xFFB8BCCF),
            )
        } else if (filtered.isEmpty() && !catalog.fetching) {
            Text(
                catalog.error.ifEmpty { "目录暂不可用（无网络或清单为空）。可重试、检查下载源，或导入本地模型。" },
                fontSize = 12.sp,
                color = Color(0xFFB8BCCF),
            )
        }
        for (e in filtered) {
            val t = downloads[e.model.id]
            Spacer(Modifier.height(8.dp))
            Column(
                Modifier
                    .fillMaxWidth()
                    .background(Color(0xFF0F0F23), RoundedCornerShape(8.dp))
                    .padding(10.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(e.model.name, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = Color(0xFFE0E0E0))
                    Spacer(Modifier.weight(1f))
                    Text(
                        fmtBytes(e.model.totalBytes),
                        fontSize = 11.sp,
                        color = Color(0xFF868BA7),
                    )
                }
                if (e.model.desc.isNotBlank()) {
                    Text(
                        e.model.desc,
                        fontSize = 11.sp,
                        color = Color(0xFF868BA7),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 2.dp)) {
                    Text("${e.model.board}", fontSize = 10.sp, color = Color(0xFF868BA7))
                    if (e.model.humanProfile) Text("需人味段位", fontSize = 10.sp, color = WizardAmber)
                    if (e.model.needsForceMaxNNSize) Text("需大棋盘引擎", fontSize = 10.sp, color = WizardAmber)
                }
                Spacer(Modifier.height(6.dp))
                when {
                    t?.status == "downloading" || t?.status == "pending" || t?.status == "installing" -> {
                        LinearProgressIndicator(
                            progress = {
                                if (t.totalBytes > 0) (t.doneBytes.toFloat() / t.totalBytes) else 0f
                            },
                            modifier = Modifier.fillMaxWidth().height(4.dp),
                            color = WizardAccent,
                            trackColor = Color(0xFF2A3A5C),
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "下载中 ${percentOf(t.doneBytes, t.totalBytes)} · " +
                                "${fmtBytes(t.doneBytes)}/${fmtBytes(t.totalBytes)} · " +
                                formatSpeed(t.speedBps) +
                                (if (t.fileCount > 1) " · 文件 ${t.fileIndex + 1}/${t.fileCount}" else ""),
                            fontSize = 10.sp,
                            color = Color(0xFFB8BCCF),
                            fontFamily = FontFamily.Monospace,
                        )
                        Text(
                            "取消",
                            fontSize = 11.sp,
                            color = WizardErr,
                            modifier = Modifier
                                .clickable { vm.cancelDownload(e.model.id) }
                                .padding(top = 2.dp),
                        )
                    }
                    t?.status == "wait_confirm" -> {
                        Text("蜂窝网络下载需确认：${t.message}", fontSize = 11.sp, color = WizardAmber)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                "继续下载",
                                fontSize = 12.sp,
                                color = WizardAccent,
                                modifier = Modifier.clickable { vm.confirmDownload(e.model.id) }.padding(2.dp),
                            )
                            Text(
                                "取消",
                                fontSize = 12.sp,
                                color = Color(0xFF868BA7),
                                modifier = Modifier.clickable { vm.cancelDownload(e.model.id) }.padding(2.dp),
                            )
                        }
                    }
                    t?.status == "failed" -> {
                        Text("失败：${t.message}", fontSize = 11.sp, color = WizardErr, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(
                            "重试",
                            fontSize = 12.sp,
                            color = WizardAccent,
                            modifier = Modifier.clickable { vm.downloadModel(e.model.id) }.padding(2.dp),
                        )
                    }
                    e.installed -> Text("已安装 ✓", fontSize = 12.sp, color = WizardOk)
                    else -> Text(
                        "下载并安装",
                        fontSize = 12.sp,
                        color = WizardAccent,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.clickable { vm.downloadModel(e.model.id) }.padding(2.dp),
                    )
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        Text(
            "导入本地模型（.bin.gz 与同名加速文件一起选）",
            fontSize = 12.sp,
            color = WizardAccent,
            modifier = Modifier
                .clickable { onImportClick() }
                .padding(vertical = 4.dp),
        )
        if (ui.storageHint.isNotEmpty()) {
            Text(ui.storageHint, fontSize = 11.sp, color = WizardOk)
        }
    }
}

@Composable
private fun WizardSelfCheck(w: WizardUiState, vm: DebugViewModel, ui: DebugUiState) {
    WizardPanelCard {
        Text(
            "启动自检：启动引擎 → name/version → kata-list-params → 极短分析后取消",
            fontSize = 12.sp,
            color = Color(0xFFB8BCCF),
        )
        Spacer(Modifier.height(8.dp))
        Text(
            "当前模型：" + (ui.modelPath.substringAfterLast('/').ifBlank { "未设置" }),
            fontSize = 12.sp,
            color = Color(0xFFE0E0E0),
        )
        if (ui.modelSummary.isNotEmpty()) {
            Text(ui.modelSummary, fontSize = 11.sp, color = Color(0xFF868BA7))
        }
        Spacer(Modifier.height(8.dp))
        for (c in w.checks) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 2.dp)) {
                Text(
                    if (c.pass) "✓" else "✗",
                    color = if (c.pass) WizardOk else WizardErr,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                )
                Spacer(Modifier.width(8.dp))
                Column {
                    Text(c.name, fontSize = 12.sp, color = Color(0xFFE0E0E0))
                    Text(c.detail, fontSize = 10.sp, color = Color(0xFF868BA7))
                }
            }
        }
        if (w.checkRunning) {
            Spacer(Modifier.height(8.dp))
            LinearProgressIndicator(
                modifier = Modifier.fillMaxWidth().height(4.dp),
                color = WizardAccent,
                trackColor = Color(0xFF2A3A5C),
            )
            Spacer(Modifier.height(6.dp))
            Text(
                "自检进行中… 首次加载 NPU 模型通常需要 1–2 分钟，请耐心等待",
                fontSize = 11.sp,
                color = WizardAmber,
            )
        }
        if (w.checkMessage.isNotEmpty() && !w.checkRunning) {
            Spacer(Modifier.height(8.dp))
            Text(
                w.checkMessage,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                color = if (w.finished) WizardOk else WizardErr,
            )
        }
    }
}

private fun percentOf(done: Long, total: Long): String =
    if (total > 0) "${done * 100 / total}%" else "0%"

private fun fmtBytes(v: Long): String = when {
    v >= 1 shl 20 -> String.format(java.util.Locale.US, "%.1f MB", v / 1048576.0)
    v >= 1000 -> String.format(java.util.Locale.US, "%.1f KB", v / 1024.0)
    else -> "$v B"
}

private fun formatSpeed(bps: Long): String = when {
    bps <= 0 -> ""
    bps >= 1_000_000 -> String.format("%.1f MB/s", bps / 1_000_000.0)
    bps >= 1000 -> String.format("%.0f KB/s", bps / 1000.0)
    else -> "$bps B/s"
}
