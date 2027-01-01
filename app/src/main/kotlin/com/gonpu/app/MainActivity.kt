package com.gonpu.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/** 入口：底栏三个页签 —— 分析（主页）/ 对弈（入口）/ 调试。 */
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
                                NavigationBarItem(
                                    selected = tab == 0,
                                    onClick = { tab = 0 },
                                    icon = {
                                        Text(
                                            "分析",
                                            fontSize = 14.sp,
                                            fontWeight = if (tab == 0) FontWeight.Bold else FontWeight.Normal,
                                        )
                                    },
                                )
                                NavigationBarItem(
                                    selected = tab == 1,
                                    onClick = { tab = 1 },
                                    icon = {
                                        Text(
                                            "对弈",
                                            fontSize = 14.sp,
                                            fontWeight = if (tab == 1) FontWeight.Bold else FontWeight.Normal,
                                        )
                                    },
                                )
                                NavigationBarItem(
                                    selected = tab == 2,
                                    onClick = { tab = 2 },
                                    icon = {
                                        Text(
                                            "调试",
                                            fontSize = 14.sp,
                                            fontWeight = if (tab == 2) FontWeight.Bold else FontWeight.Normal,
                                        )
                                    },
                                )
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
                                1 -> GameScreen(vm)
                                else -> DebugScreen(vm)
                            }
                        }
                    }
                }
            }
        }
    }
}
