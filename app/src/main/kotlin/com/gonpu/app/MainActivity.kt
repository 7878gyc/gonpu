package com.gonpu.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/** 入口：底栏四个页签 —— 分析（主页）/ 对弈（入口）/ 模型 / 调试。 */
class MainActivity : ComponentActivity() {

    private val vm: DebugViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                Surface(modifier = Modifier.fillMaxSize()) {
                    var tab by rememberSaveable { mutableIntStateOf(0) }
                    Scaffold(
                        bottomBar = {
                            NavigationBar {
                                NavTab("分析", selected = tab == 0) { tab = 0 }
                                NavTab("对弈", selected = tab == 1) { tab = 1 }
                                NavTab("模型", selected = tab == 2) { tab = 2 }
                                NavTab("调试", selected = tab == 3) { tab = 3 }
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
                                2 -> ModelScreen(vm)
                                else -> DebugScreen(vm)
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
                fontSize = 13.sp,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
            )
        },
    )
}
