package com.gonpu.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * 入口：底栏五个页签 —— 分析（主页）/ 对弈 / 棋谱 / 模型 / 设置；
 * 「调试（开发者工具箱）」从设置页进入（tab=5），带返回按钮。
 */
class MainActivity : ComponentActivity() {

    private val vm: DebugViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                Surface(modifier = Modifier.fillMaxSize()) {
                    val wizardVisible by vm.wizardVisible.collectAsState()
                    var tab by rememberSaveable { mutableIntStateOf(0) }
                    if (wizardVisible) {
                        WizardScreen(vm, onClose = { tab = 3 })
                        return@Surface
                    }
                    Scaffold(
                        bottomBar = {
                            NavigationBar {
                                NavTab("分析", selected = tab == 0) { tab = 0 }
                                NavTab("对弈", selected = tab == 1) { tab = 1 }
                                NavTab("棋谱", selected = tab == 2) { tab = 2 }
                                NavTab("模型", selected = tab == 3) { tab = 3 }
                                NavTab("设置", selected = tab == 4 || tab == 5) { tab = 4 }
                            }
                        },
                    ) { padding ->
                        Box(
                            Modifier
                                .padding(padding)
                                .fillMaxSize(),
                        ) {
                            when (tab) {
                                0 -> AnalysisScreen(vm, onOpenGame = { tab = 1 })
                                1 -> GameScreen(vm, onOpenAnalysis = { tab = 0 })
                                2 -> GameLibraryScreen(vm, onOpenAnalysis = { tab = 0 })
                                3 -> ModelScreen(vm)
                                4 -> SettingsScreen(
                                    vm = vm,
                                    onOpenModels = { tab = 3 },
                                    onOpenDebug = { tab = 5 },
                                )
                                else -> Column(Modifier.fillMaxSize()) {
                                    Row(
                                        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                                        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
                                    ) {
                                        OutlinedButton(
                                            onClick = { tab = 4 },
                                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                        ) { Text("← 返回设置", fontSize = 12.sp) }
                                        Text(
                                            "  开发者工具箱（调试）",
                                            fontSize = 14.sp,
                                            fontWeight = FontWeight.Bold,
                                        )
                                    }
                                    Box(Modifier.weight(1f).fillMaxWidth()) {
                                        DebugScreen(vm)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RowScope.NavTab(label: String, selected: Boolean, onClick: () -> Unit) {
    NavigationBarItem(
        selected = selected,
        onClick = onClick,
        icon = {
            Text(
                label,
                fontSize = 12.sp,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
            )
        },
    )
}
