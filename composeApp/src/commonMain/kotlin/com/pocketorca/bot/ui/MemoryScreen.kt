package com.pocketorca.bot.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pocketorca.bot.core.MemoryAdmin
import com.pocketorca.bot.core.MemoryProposal
import com.pocketorca.bot.core.MemorySnapshot
import kotlinx.coroutines.launch

/**
 * 记忆页（BRIEF 模块 E：记忆手工读写，藏"高级"）：
 * 事实层清单 / 候选事实采纳 / 原文层会话 / 开关 / 导出与清空。
 * 只读 + 少量操作，不做富文本编辑；数据全部来自 [MemoryAdmin]。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MemoryScreen(admin: MemoryAdmin?, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    var snap by remember { mutableStateOf(MemorySnapshot()) }
    var msg by remember { mutableStateOf("") }
    var confirmClear by remember { mutableStateOf("") } // "" | facts | chats

    suspend fun reload() {
        if (admin == null) return
        snap = runCatching { admin.snapshot() }.getOrElse { snap }
    }

    LaunchedEffect(admin) { reload() }

    fun toggle(key: String, on: Boolean) {
        scope.launch {
            admin?.setSwitch(key, on)
            reload()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("记忆", fontSize = 17.sp) },
                navigationIcon = { TextButton(onClick = onBack) { Text("返回") } },
                actions = {
                    TextButton(onClick = { scope.launch { reload() } }) { Text("刷新") }
                },
            )
        },
    ) { inner ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(inner)
                .padding(horizontal = 16.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (admin == null) {
                Text("记忆服务未接入（演示模式）", fontSize = 12.sp)
                Spacer(Modifier.height(20.dp))
                return@Scaffold
            }

            // ---- 开关 ----
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(horizontal = 14.dp, vertical = 8.dp)) {
                    SwitchRow("注入记忆到对话", snap.injectOn) { toggle("inject", it) }
                    HorizontalDivider()
                    SwitchRow("事实层（三元组）", snap.factsOn) { toggle("facts", it) }
                    HorizontalDivider()
                    SwitchRow("显式写入（记住…）", snap.writeOn) { toggle("write", it) }
                    HorizontalDivider()
                    SwitchRow("自动抽取（每轮多一次模型调用）", snap.extractOn) { toggle("extract", it) }
                }
            }

            // ---- 系统提示词（S0）：可编辑，便于按模型档位调整 ----
            var s0 by remember { mutableStateOf("") }
            LaunchedEffect(admin) {
                runCatching { admin.systemPrompt() }.onSuccess { s0 = it }
            }
            Section("系统提示词（S0）", "改完点保存，下一轮对话生效")
            OutlinedTextField(
                value = s0,
                onValueChange = { s0 = it },
                modifier = Modifier.fillMaxWidth().heightIn(min = 160.dp, max = 360.dp),
                textStyle = MaterialTheme.typography.bodySmall.copy(
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.sp,
                ),
                placeholder = { Text("留空并保存 = 恢复内置默认提示词", fontSize = 12.sp) },
                shape = androidx.compose.foundation.shape.RoundedCornerShape(10.dp),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { scope.launch { msg = admin.saveSystemPrompt(s0) } }) { Text("保存") }
                TextButton(onClick = {
                    scope.launch {
                        msg = admin.saveSystemPrompt("")
                        runCatching { admin.systemPrompt() }.onSuccess { s0 = it }
                    }
                }) { Text("恢复默认") }
                Text("${s0.length} 字", fontSize = 11.sp, color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.6f))
            }

            if (snap.lastError.isNotEmpty()) {
                Text(
                    "最近错误：" + snap.lastError,
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.error,
                )
            }

            // ---- 事实层 ----
            Section("事实层", "${snap.facts.size} 条生效事实")
            if (snap.facts.isEmpty()) {
                Text(
                    "还没有记住任何事实。对助手说「记住：…」就会出现在这里。",
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.6f),
                )
            } else {
                Column(Modifier.fillMaxWidth()) {
                    for (l in snap.facts.take(120)) {
                        Text(
                            l, fontSize = 11.sp, fontFamily = FontFamily.Monospace,
                            modifier = Modifier.padding(vertical = 1.dp),
                        )
                    }
                }
            }

            // ---- 候选 ----
            if (snap.proposals.isNotEmpty()) {
                Section("待确认候选", "来自自动抽取，未达直写置信度")
                for (p in snap.proposals) ProposalRow(
                    p = p,
                    onAccept = { scope.launch { msg = admin.acceptProposal(p.index); reload() } },
                    onIgnore = { scope.launch { msg = admin.ignoreProposal(p.index); reload() } },
                )
            }

            // ---- 原文层 ----
            Section("原文层", "会话消息 ${snap.chatCount} 条")
            for (l in snap.recent) {
                Text(
                    l, fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.75f),
                    modifier = Modifier.padding(vertical = 1.dp),
                )
            }
            if (snap.recent.isEmpty()) Text("（暂无）", fontSize = 11.sp)

            // ---- 导出与清空 ----
            Section("导出与清空", "数据都在本机；导出后可自行备份")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = {
                    scope.launch {
                        val r = admin.export()
                        clipboard.setText(AnnotatedString(r.text))
                        msg = if (r.path.isNotEmpty()) "已复制到剪贴板，并写入：${r.path}" else "已复制到剪贴板"
                    }
                }) { Text("导出并复制") }
                TextButton(onClick = { confirmClear = "facts" }) { Text("清空事实层") }
                TextButton(onClick = { confirmClear = "chats" }) { Text("清空会话原文") }
            }
            if (confirmClear.isNotEmpty()) {
                Text(
                    if (confirmClear == "facts") "确认清空全部事实与候选？不可撤销。" else "确认清空会话原文？recall_chat 将搜不到历史。",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.error,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = {
                        val which = confirmClear
                        confirmClear = ""
                        scope.launch {
                            msg = if (which == "facts") admin.clearFacts() else admin.clearChats()
                            reload()
                        }
                    }) { Text("确认清空") }
                    TextButton(onClick = { confirmClear = "" }) { Text("取消") }
                }
            }
            if (msg.isNotEmpty()) {
                Text(msg, fontSize = 11.sp, color = MaterialTheme.colorScheme.primary)
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(label, fontSize = 13.sp, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun Section(title: String, subtitle: String) {
    Spacer(Modifier.height(4.dp))
    Text("$title · $subtitle", fontSize = 13.sp, style = MaterialTheme.typography.titleSmall)
}

@Composable
private fun ProposalRow(p: MemoryProposal, onAccept: () -> Unit, onIgnore: () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(
            p.text,
            fontSize = 11.sp,
            fontFamily = FontFamily.Monospace,
            modifier = Modifier.weight(1f).padding(end = 6.dp),
        )
        TextButton(onClick = onAccept) { Text("采纳", fontSize = 11.sp) }
        TextButton(onClick = onIgnore) { Text("忽略", fontSize = 11.sp) }
    }
}
