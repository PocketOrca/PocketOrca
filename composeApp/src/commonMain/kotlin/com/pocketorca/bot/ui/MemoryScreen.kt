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
                title = { Text(L("记忆","Memory"), fontSize = 17.sp) },
                navigationIcon = { TextButton(onClick = onBack) { Text(L("返回","Back")) } },
                actions = {
                    TextButton(onClick = { scope.launch { reload() } }) { Text(L("刷新","Refresh")) }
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
                Text(L("记忆服务未接入（演示模式）","Memory service not connected (demo)"), fontSize = 12.sp)
                Spacer(Modifier.height(20.dp))
                return@Scaffold
            }

            // ---- 开关 ----
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(horizontal = 14.dp, vertical = 8.dp)) {
                    SwitchRow(L("注入记忆到对话","Inject memory into chat"), snap.injectOn) { toggle("inject", it) }
                    HorizontalDivider()
                    SwitchRow(L("事实层（三元组）","Fact layer (triples)"), snap.factsOn) { toggle("facts", it) }
                    HorizontalDivider()
                    SwitchRow(L("显式写入（记住…）","Explicit write (\"remember…\")"), snap.writeOn) { toggle("write", it) }
                    HorizontalDivider()
                    SwitchRow(L("自动抽取（每轮多一次模型调用）","Auto extraction (one extra model call per turn)"), snap.extractOn) { toggle("extract", it) }
                }
            }

            // ---- 系统提示词（S0）：可编辑，便于按模型档位调整 ----
            var s0 by remember { mutableStateOf("") }
            LaunchedEffect(admin) {
                runCatching { admin.systemPrompt() }.onSuccess { s0 = it }
            }
            Section(L("系统提示词（S0）","System prompt (S0)"), L("改完点保存，下一轮对话生效","Tap save; takes effect next turn"))
            OutlinedTextField(
                value = s0,
                onValueChange = { s0 = it },
                modifier = Modifier.fillMaxWidth().heightIn(min = 160.dp, max = 360.dp),
                textStyle = MaterialTheme.typography.bodySmall.copy(
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.sp,
                ),
                placeholder = { Text(L("留空并保存 = 恢复内置默认提示词","Save empty to restore the built-in default"), fontSize = 12.sp) },
                shape = androidx.compose.foundation.shape.RoundedCornerShape(10.dp),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { scope.launch { msg = admin.saveSystemPrompt(s0) } }) { Text(L("保存","Save")) }
                TextButton(onClick = {
                    scope.launch {
                        msg = admin.saveSystemPrompt("")
                        runCatching { admin.systemPrompt() }.onSuccess { s0 = it }
                    }
                }) { Text(L("恢复默认","Reset to default")) }
                Text("${s0.length} " + L("字", "chars"), fontSize = 11.sp, color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.6f))
            }

            if (snap.lastError.isNotEmpty()) {
                Text(
                    L("最近错误：","Last error: ") + snap.lastError,
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.error,
                )
            }

            // ---- 事实层 ----
            Section(L("事实层","Facts"), "${snap.facts.size} " + L("条生效事实", "active facts"))
            if (snap.facts.isEmpty()) {
                Text(
                    L("还没有记住任何事实。对助手说「记住：…」就会出现在这里。","Nothing remembered yet. Tell the assistant \"remember: …\" and it appears here."),
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.6f),
                )
            } else {
                Column(Modifier.fillMaxWidth()) {
                    var confirmDelete by remember { mutableStateOf("") } // 待确认删除的 fact id
                    for (f in snap.facts.take(120)) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                f.text, fontSize = 11.sp, fontFamily = FontFamily.Monospace,
                                modifier = Modifier.weight(1f).padding(vertical = 1.dp),
                            )
                            TextButton(onClick = { confirmDelete = if (confirmDelete == f.id) "" else f.id }) {
                                Text(L("删", "Del"), fontSize = 11.sp)
                            }
                        }
                        if (confirmDelete == f.id) {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    L("确认删除这条记忆？不可撤销。", "Delete this memory? Irreversible."),
                                    fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.weight(1f),
                                )
                                TextButton(onClick = {
                                    val id = f.id
                                    confirmDelete = ""
                                    scope.launch { msg = admin.deleteFact(id); reload() }
                                }) { Text(L("确认删除", "Delete"), fontSize = 11.sp) }
                                TextButton(onClick = { confirmDelete = "" }) { Text(L("取消", "Cancel"), fontSize = 11.sp) }
                            }
                        }
                    }
                }
            }

            // ---- 候选 ----
            if (snap.proposals.isNotEmpty()) {
                Section(L("待确认候选","Pending candidates"), L("来自自动抽取，未达直写置信度","From auto extraction, below auto-write confidence"))
                for (p in snap.proposals) ProposalRow(
                    p = p,
                    onAccept = { scope.launch { msg = admin.acceptProposal(p.index); reload() } },
                    onIgnore = { scope.launch { msg = admin.ignoreProposal(p.index); reload() } },
                )
            }

            // ---- 原文层 ----
            Section(L("原文层","Raw chat"), L("会话消息 ","Chat messages: ") + "${snap.chatCount}")
            for (l in snap.recent) {
                Text(
                    l, fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.75f),
                    modifier = Modifier.padding(vertical = 1.dp),
                )
            }
            if (snap.recent.isEmpty()) Text(L("（暂无）","(empty)"), fontSize = 11.sp)

            // ---- 导出与清空 ----
            Section(L("导出与清空","Export and clear"), L("数据都在本机；导出后可自行备份","All data stays on device; export to back up"))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = {
                    scope.launch {
                        val r = admin.export()
                        clipboard.setText(AnnotatedString(r.text))
                        msg = if (r.path.isNotEmpty()) L("已复制到剪贴板，并写入：","Copied to clipboard and written to: ") + "${r.path}" else L("已复制到剪贴板","Copied to clipboard")
                    }
                }) { Text(L("导出并复制","Export and copy")) }
                TextButton(onClick = { confirmClear = "facts" }) { Text(L("清空事实层","Clear facts")) }
                TextButton(onClick = { confirmClear = "chats" }) { Text(L("清空会话原文","Clear raw chat")) }
            }
            if (confirmClear.isNotEmpty()) {
                Text(
                    if (confirmClear == "facts") L("确认清空全部事实与候选？不可撤销。","Clear all facts and candidates? Irreversible.") else L("确认清空会话原文？recall_chat 将搜不到历史。","Clear all raw chat? recall_chat will find nothing."),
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
                    }) { Text(L("确认清空","Clear")) }
                    TextButton(onClick = { confirmClear = "" }) { Text(L("取消","Cancel")) }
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
        TextButton(onClick = onAccept) { Text(L("采纳","Accept"), fontSize = 11.sp) }
        TextButton(onClick = onIgnore) { Text(L("忽略","Dismiss"), fontSize = 11.sp) }
    }
}
