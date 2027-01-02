package com.gonpu.app

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * 「棋谱」页：本地 SGF 库（files/sgfs）。对局结束自动保存、落子自动写草稿；
 * 点击任意条目在「分析」页打开走查；支持导入 SGF、删除。
 */
@Composable
fun GameLibraryScreen(vm: DebugViewModel, onOpenAnalysis: () -> Unit) {
    val sgfs by vm.sgfs.collectAsState()
    val scroll = rememberScrollState()
    var deleteTarget by remember { mutableStateOf<SgfEntry?>(null) }

    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri -> if (uri != null) vm.importSgf(uri) }

    LaunchedEffect(Unit) { vm.refreshSgfs() }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scroll)
            .padding(horizontal = 10.dp, vertical = 8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Text("棋谱库", fontSize = 18.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            OutlinedButton(
                onClick = { importLauncher.launch(arrayOf("*/*")) },
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
            ) { Text("导入 SGF", fontSize = 12.sp) }
        }
        Spacer(Modifier.height(4.dp))
        Text(
            "对局结束自动存入棋谱库；对弈中每手自动写草稿（异常退出后在此可找到未完成对局）。点击条目在分析页打开。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(6.dp))

        if (sgfs.isEmpty()) {
            Box(Modifier.fillMaxWidth().padding(vertical = 32.dp), contentAlignment = Alignment.Center) {
                Text(
                    "还没有棋谱。\n到「对弈」下一局，或点右上角「导入 SGF」。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        for (e in sgfs) {
            Card(
                Modifier
                    .fillMaxWidth()
                    .padding(vertical = 3.dp),
            ) {
                Column(Modifier.padding(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            e.name + if (e.isDraft) "" else " · ${e.date}",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.weight(1f),
                            maxLines = 2,
                        )
                        Text(
                            "${e.moves} 手" + if (e.result.isNotBlank()) " · ${e.result}" else "",
                            fontSize = 11.sp,
                            color = if (e.result.isNotBlank()) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (e.isDraft) {
                        Text(
                            "草稿 · ${e.date}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.tertiary,
                        )
                    }
                    Spacer(Modifier.height(4.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        OutlinedButton(
                            onClick = { vm.openSgfFile(e.file) { onOpenAnalysis() } },
                            enabled = e.moves > 0,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                        ) { Text("在分析页打开", fontSize = 12.sp) }
                        OutlinedButton(
                            onClick = { deleteTarget = e },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                        ) { Text("删除", fontSize = 12.sp, color = MaterialTheme.colorScheme.error) }
                    }
                }
            }
        }
        Spacer(Modifier.height(8.dp))
    }

    deleteTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text("删除棋谱", fontSize = 15.sp) },
            text = { Text("将删除「${target.name}」（${target.moves} 手），不可恢复。", fontSize = 13.sp) },
            confirmButton = {
                TextButton(onClick = {
                    vm.deleteSgfFile(target.file)
                    deleteTarget = null
                }) { Text("删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { deleteTarget = null }) { Text("取消") }
            },
        )
    }
}
