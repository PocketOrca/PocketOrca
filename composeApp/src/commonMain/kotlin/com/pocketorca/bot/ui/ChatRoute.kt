package com.pocketorca.bot.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pocketorca.bot.core.ChatMessage
import com.pocketorca.bot.core.ChatState
import com.pocketorca.bot.core.CitationSource
import com.pocketorca.bot.core.Role
import com.pocketorca.bot.core.Settings
import kotlinx.coroutines.launch

/**
 * 对话主屏（对应 web 端 ChatRoute + TopBar + MessageList + InputBar）。
 * 视觉：主题极光背景 + 毛玻璃浮层（顶栏/输入区）+ 全局动效（极光漂移/消息入场/光标脉冲）。
 */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun ChatRoute(
    state: ChatState,
    settings: Settings,
    onInput: (String) -> Unit,
    onSend: () -> Unit,
    onStop: () -> Unit,
    onNewChat: () -> Unit,
    onOpenHistory: () -> Unit,
    onOpenSettings: () -> Unit,
    onRegen: (Int) -> Unit,
    /** vc59 引用：点消息「引用」→ 整条消息全文进入待引用（输入区上方引用条）；发送时挂到新 user 消息。 */
    onQuote: (String) -> Unit = {},
    onClearQuote: () -> Unit = {},
    /** vc59 用户气泡「重新发送」：截断到该条 user（含）并重跑。 */
    onResend: (Int) -> Unit = {},
    /** vc56 顶栏模型下拉：当前端点 /models 列表 + 点选回调（空列表=未拉取，标签不可点）。 */
    models: List<String> = emptyList(),
    onPickModel: (String) -> Unit = {},
) {
    val messages = state.messages
    val citations = state.citations
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    var copiedIndex by remember { mutableStateOf(-1) }
    // UI 批次 2 §3：引用卡片（点 [n] 角标弹出对应来源，标题+URL+页内日期）
    var citeCard by remember { mutableStateOf<CitationSource?>(null) }

    // 反向列表（reverseLayout）：index 0 固定在底部，流式增长天然贴底，不再依赖逐帧补滚动。
    // 用户上拖即离开 index 0，新内容不会把画面拽回；L("回到底部","Back to bottom")（或点「↓」）才恢复跟随。
    val atBottom by remember {
        derivedStateOf {
            listState.firstVisibleItemIndex == 0 && listState.firstVisibleItemScrollOffset < 24
        }
    }

    // 消息数量变化（发送 / 重新生成）或切换会话 → L("回到底部","Back to bottom")。
    LaunchedEffect(state.currentId, messages.size) {
        if (messages.isEmpty()) return@LaunchedEffect
        listState.animateScrollToItem(0)
    }

    Box(Modifier.fillMaxSize().imePadding()) {
        ThemeBackground(style = settings.bgStyle)

        Column(Modifier.fillMaxSize()) {
            Box(Modifier.weight(1f).fillMaxWidth()) {
                if (messages.isEmpty()) {
                    EmptyState()
                } else {
                    LazyColumn(
                        state = listState,
                        reverseLayout = true,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 78.dp, bottom = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        val display = messages.asReversed()
                        itemsIndexed(display, key = { _, m -> m.id }) { i, msg ->
                            val orig = messages.lastIndex - i
                            MessageRow(
                                modifier = Modifier,
                                msg = msg,
                                fontSp = settings.fontSize,
                                textColor = messageTextColor(settings.fontColor),
                                sources = citations[msg.id],
                                onCite = { citeCard = it },
                                copied = copiedIndex == orig,
                                onCopy = {
                                    clipboard.setText(AnnotatedString(msg.text))
                                    copiedIndex = orig
                                },
                                onRegen = { onRegen(orig) },
                                onQuote = { onQuote(msg.text) },
                                onResend = { onResend(orig) },
                            )
                        }
                    }
                }
                if (!atBottom && messages.isNotEmpty()) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(end = 16.dp, bottom = 12.dp)
                            .size(38.dp)
                            .glassSurface(glass = settings.glass, shape = CircleShape)
                            .clip(CircleShape)
                            .clickable(onClickLabel = L("回到底部","Back to bottom")) {
                                scope.launch {
                                    listState.animateScrollToItem(0)
                                }
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text("↓", fontSize = 16.sp, color = MaterialTheme.colorScheme.onSurface)
                    }
                }
            }

            if (state.error.isNotBlank() || state.stats.isNotBlank() || state.toolLines.isNotEmpty()) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 22.dp, vertical = 2.dp),
                ) {
                    if (state.toolLines.isNotEmpty()) {
                        // P2-5：工具状态行独立区域（灰度/主题色小字），不与正文混段
                        Text(
                            state.toolLines.joinToString("\n"),
                            fontSize = 11.sp,
                            lineHeight = 15.sp,
                            color = MaterialTheme.colorScheme.primary.copy(alpha = 0.85f),
                        )
                    }
                    if (state.error.isNotBlank()) {
                        Text("⚠ ${state.error}", fontSize = 12.sp, color = MaterialTheme.colorScheme.error)
                    }
                    if (state.stats.isNotBlank()) {
                        Text(state.stats, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }

            InputArea(
                input = state.input,
                streaming = state.streaming,
                canSend = state.input.isNotBlank() && settings.canSend,
                glass = settings.glass,
                quote = state.quote,
                onInput = onInput,
                onSend = onSend,
                onStop = onStop,
                onClearQuote = onClearQuote,
            )
        }

        TopBarRow(
            modifier = Modifier.align(Alignment.TopCenter),
            // 顶栏只显示模型名：本地 .gguf 路径（/storage/.../xxx.gguf）截取文件名（vc78f 用户要求）
            modelLabel = if (settings.useMock) L("Mock · 离线演示","Mock · offline demo")
                else settings.model.substringAfterLast('/').substringAfterLast('\\').ifBlank { L("未连接","Not connected") },
            glass = settings.glass,
            models = models,
            onPickModel = onPickModel,
            onOpenHistory = onOpenHistory,
            onNewChat = onNewChat,
            onOpenSettings = onOpenSettings,
        )

        // UI 批次 2 §3：引用来源卡片（底部弹层，从简不引新依赖）
        citeCard?.let { src ->
            ModalBottomSheet(onDismissRequest = { citeCard = null }) {
                CitationCard(src)
                Spacer(Modifier.height(16.dp))
            }
        }
    }
}

/** 来源卡片：标题 + 页内日期 + 可点 URL（点开系统浏览器）。 */
@Composable
private fun CitationCard(src: CitationSource) {
    val uriHandler = LocalUriHandler.current
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 8.dp),
    ) {
        Text(
            src.title,
            fontSize = 16.sp,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface,
        )
        if (src.date.isNotBlank()) {
            Spacer(Modifier.height(4.dp))
            Text(
                L("页内日期：","Page date: ") + src.date + (if (src.fromSnippet) L("（摘要）","(summary)") else ""),
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.height(8.dp))
        Text(
            src.url,
            fontSize = 13.sp,
            color = MaterialTheme.colorScheme.primary,
            textDecoration = TextDecoration.Underline,
            modifier = Modifier.clickable(onClickLabel = L("打开来源","Open source")) {
                runCatching { uriHandler.openUri(src.url) }
            },
        )
    }
}

@Composable
private fun TopBarRow(
    modifier: Modifier = Modifier,
    modelLabel: String,
    glass: Boolean,
    models: List<String>,
    onPickModel: (String) -> Unit,
    onOpenHistory: () -> Unit,
    onNewChat: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    // vc56：左上角模型名 → 下拉切换（只管当前端点内的模型；端点在设置页切，顶栏不塞两套状态）
    var modelMenu by remember { mutableStateOf(false) }
    Row(
        modifier = modifier
            .padding(horizontal = 10.dp, vertical = 8.dp)
            .fillMaxWidth()
            .glassSurface(glass = glass, shape = RoundedCornerShape(22.dp))
            .height(50.dp)
            .padding(horizontal = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        OrcaMark(size = 34.dp, modifier = Modifier.padding(start = 6.dp))
        Spacer(Modifier.width(8.dp))
        Box(
            // vc57：标签区必须 weight(1f) 弹性压缩——vc56 丢了 weight，长模型名把右侧三键挤出屏（真机实锤）
            modifier = Modifier.weight(1f),
        ) {
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .clickable(
                        enabled = models.isNotEmpty(),
                        onClickLabel = L("切换模型","Switch model"),
                    ) { modelMenu = true }
                    .padding(horizontal = 4.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    modelLabel,
                    fontSize = 14.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                if (models.isNotEmpty()) {
                    Spacer(Modifier.width(4.dp))
                    Text("▾", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            DropdownMenu(expanded = modelMenu, onDismissRequest = { modelMenu = false }) {
                models.forEach { id ->
                    DropdownMenuItem(
                        // 显示文件名，选中仍回传完整 id（本地 gguf 路径不进 UI）
                        text = { Text(id.substringAfterLast('/').substringAfterLast('\\'), fontSize = 13.sp) },
                        onClick = {
                            onPickModel(id)
                            modelMenu = false
                        },
                    )
                }
            }
        }
        Spacer(Modifier.weight(1f))
        TopIcon(TopIcons.History, L("历史对话","History"), onOpenHistory)
        TopIcon(TopIcons.NewChat, L("新对话","New chat"), onNewChat)
        TopIcon(TopIcons.Settings, L("设置","Settings"), onOpenSettings)
    }
}

@Composable
private fun TopIcon(icon: ImageVector, label: String, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .defaultMinSize(minWidth = 42.dp, minHeight = 42.dp)
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClickLabel = label) { onClick() },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.size(22.dp),
        )
    }
}

@Composable
private fun EmptyState() {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            OrcaMark(size = 112.dp)
            Spacer(Modifier.height(0.dp))
            Text(
                "PocketOrca",
                fontSize = 24.sp,
                fontFamily = BrandFont,
                color = MaterialTheme.colorScheme.onBackground,
            )
        }
    }
}

/**
 * vc59：被引用原文块——整段全文展示（不截断），小一号字 + 淡底 + 左侧主题色竖条。
 * 用在用户气泡内（被引用消息原文显示在用户新消息正文上方）。
 */
@Composable
private fun QuoteBlock(text: String, fontSp: Int, textColor: Color) {
    val qSp = (fontSp - 2).coerceAtLeast(11)
    Row(
        Modifier
            .fillMaxWidth()
            .padding(bottom = 6.dp)
            .height(IntrinsicSize.Min)
            .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.06f), RoundedCornerShape(8.dp)),
    ) {
        Box(
            Modifier
                .width(3.dp)
                .fillMaxHeight()
                .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.7f)),
        )
        Spacer(Modifier.width(8.dp))
        Column(Modifier.padding(vertical = 6.dp, horizontal = 0.dp).weight(1f)) {
            Text(
                L("引用","Quote"),
                fontSize = 10.sp,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.primary,
            )
            Text(
                text,
                fontSize = qSp.sp,
                lineHeight = (qSp * 1.4f).sp,
                color = textColor.copy(alpha = 0.75f),
            )
        }
        Spacer(Modifier.width(8.dp))
    }
}

@Composable
private fun MessageRow(
    modifier: Modifier = Modifier,
    msg: ChatMessage,
    fontSp: Int,
    textColor: Color,
    sources: List<CitationSource>? = null,
    onCite: (CitationSource) -> Unit = {},
    copied: Boolean,
    onCopy: () -> Unit,
    onRegen: () -> Unit,
    onQuote: () -> Unit,
    onResend: () -> Unit,
) {
    if (msg.role == Role.USER) {
        Column(modifier.fillMaxWidth(), horizontalAlignment = Alignment.End) {
            Box(
                modifier = Modifier
                    .widthIn(max = 300.dp)
                    // vc55 §5（方案 A）：气泡底改中性色（primary 淡化蒙层），字色跟随设置页 fontColor，
                    // 与助手气泡统一；原来底=primary、字=onPrimary 写死，fontColor=柔和/高对比在亮主题下对比度崩。
                    .background(
                        MaterialTheme.colorScheme.primary.copy(alpha = 0.16f),
                        RoundedCornerShape(18.dp, 18.dp, 5.dp, 18.dp),
                    )
                    .padding(horizontal = 14.dp, vertical = 10.dp),
            ) {
                Column {
                    // vc59：被引用的原文（整段）显示在气泡内正文上方
                    if (msg.quote.isNotBlank()) QuoteBlock(msg.quote, fontSp, textColor)
                    Text(
                        msg.text,
                        fontSize = fontSp.sp,
                        lineHeight = (fontSp * 1.5f).sp,
                        color = textColor,
                    )
                }
            }
            // vc59：用户气泡操作行——引用 / 重新发送（与助手操作行同款式）
            if (msg.done && msg.text.isNotBlank()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = onQuote, modifier = Modifier.height(38.dp)) {
                        Text(L("引用","Quote"), fontSize = 12.sp)
                    }
                    TextButton(onClick = onResend, modifier = Modifier.height(38.dp)) {
                        Text(L("重新发送","Resend"), fontSize = 12.sp)
                    }
                }
            }
        }
    } else {
        Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Start) {
            Box(
                modifier = Modifier
                    .size(32.dp)
                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.28f), CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                OrcaMark(size = 20.dp)
            }
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                // vc73b：4B 会把换行写成字面 HTML 实体（&#10;/&#xA;，训练残留），显示层兜底转回换行
                val shownText = msg.text.replace(Regex("(?i)&#10;|&#x0?a;"), "\n")
                Row(verticalAlignment = Alignment.Bottom) {
                    if (msg.text.isNotEmpty()) {
                        if (msg.streaming) {
                            Text(
                                shownText,
                                fontSize = fontSp.sp,
                                lineHeight = (fontSp * 1.5f).sp,
                                color = textColor,
                            )
                        } else {
                            // UI 批次 2 §1/§2/§3：收流完成后三分支——
                            // 有来源表 → CitationText（[n] 角标可点，编造编号按普通文本）；
                            // 无来源表 → markdown 渲染（0.38.1 锁版）；
                            // 两者均包 SelectionContainer（§2 划选复制；流式中不启用）。
                            // 坑（vc8 实锤）：markdown 依赖锁 0.38.1，禁升 0.40.x+。
                            SelectionContainer {
                                if (sources.isNullOrEmpty()) {
                                    MarkdownBodyCompat(shownText, fontSp, textColor)
                                } else {
                                    CitationText(
                                        shownText,
                                        fontSize = fontSp.sp,
                                        lineHeight = (fontSp * 1.5f).sp,
                                        color = textColor,
                                        sources = sources,
                                        onCite = onCite,
                                    )
                                }
                            }
                        }
                    } else if (msg.streaming) {
                        ThinkingDots(fontSp)
                    }
                    if (msg.streaming && msg.text.isNotEmpty()) {
                        StreamingCursor(fontSp)
                    }
                }
                if (msg.done && msg.text.isNotBlank()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = onCopy, modifier = Modifier.height(38.dp)) {
                            Text(if (copied) L("已复制","Copied") else L("复制","Copy"), fontSize = 12.sp)
                        }
                        // vc59：引用整段（整条消息全文）
                        TextButton(onClick = onQuote, modifier = Modifier.height(38.dp)) {
                            Text(L("引用","Quote"), fontSize = 12.sp)
                        }
                        TextButton(onClick = onRegen, modifier = Modifier.height(38.dp)) {
                            Text(L("重新生成","Regenerate"), fontSize = 12.sp)
                        }
                    }
                }
            }
        }
    }
}

/**
 * 首字未到时的三点波浪：比静态「…」更能说明"在等模型"，避免用户以为卡死。
 * 只用一个无限动画驱动三个相位，开销极低。
 */
@Composable
private fun ThinkingDots(fontSp: Int) {
    val t by rememberInfiniteTransition(label = "dots").animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1150, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "dotsT",
    )
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.height((fontSp * 1.5f).dp),
    ) {
        repeat(3) { i ->
            val phase = ((t - i * 0.17f) % 1f + 1f) % 1f
            val lift = kotlin.math.sin(phase.toDouble() * kotlin.math.PI).toFloat()
            Box(
                Modifier
                    .padding(horizontal = 2.5.dp)
                    .offset(y = (-3.5f * lift).dp)
                    .size(6.dp)
                    .alpha(0.3f + 0.7f * lift)
                    .background(MaterialTheme.colorScheme.primary, CircleShape),
            )
        }
    }
}

/** 流式光标：细圆角条整体呼吸（不整块闪烁），与文字底对齐且略微上提，不压行距。 */
@Composable
private fun StreamingCursor(fontSp: Int) {
    val a by rememberInfiniteTransition(label = "cursor").animateFloat(
        initialValue = 0.9f,
        targetValue = 0.25f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 820, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "cursorA",
    )
    Box(
        Modifier
            .padding(start = 3.dp)
            .offset(y = (-(fontSp * 0.18f)).dp)
            .size(width = 3.dp, height = (fontSp * 1.05f).dp)
            .alpha(a)
            .background(MaterialTheme.colorScheme.primary, RoundedCornerShape(2.dp)),
    )
}

@Composable
private fun InputArea(
    input: String,
    streaming: Boolean,
    canSend: Boolean,
    glass: Boolean,
    quote: String = "",
    onInput: (String) -> Unit,
    onSend: () -> Unit,
    onStop: () -> Unit,
    onClearQuote: () -> Unit = {},
) {
    // vc59 引用：点「引用」后焦点交给输入框（键盘直接弹出，用户接着打字）
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(quote.isNotBlank()) {
        if (quote.isNotBlank()) runCatching { focusRequester.requestFocus() }
    }
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp).padding(bottom = 10.dp)) {
        // vc59 引用条：输入区上方显示被引用消息的摘录（发送时整段全文挂到新 user 消息上），× 取消
        if (quote.isNotBlank()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 6.dp)
                    .glassSurface(glass = glass, shape = RoundedCornerShape(14.dp))
                    .padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    L("↩ 引用：","↩ Quote: ") + quote.take(40).replace('\n', ' ') + if (quote.length > 40) "…" else "",
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                Box(
                    modifier = Modifier
                        .defaultMinSize(minWidth = 34.dp, minHeight = 34.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .clickable(onClickLabel = L("取消引用","Cancel quote")) { onClearQuote() },
                    contentAlignment = Alignment.Center,
                ) {
                    Text("×", fontSize = 16.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        // v0.1.1 #4 快捷指令 chips 已删（vc89，用户裁决：模板只是固定前缀一句话，无实际价值，
        // 反占输入区一行）。vc88 的 WebIntent writeLike 修复保留——那是真缺陷的回归护栏。
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .glassSurface(glass = glass, shape = RoundedCornerShape(24.dp))
                .padding(8.dp),
            verticalAlignment = Alignment.Bottom,
        ) {
            OutlinedTextField(
                value = input,
                onValueChange = onInput,
                modifier = Modifier.weight(1f).focusRequester(focusRequester),
                placeholder = { Text(L("输入消息…","Type a message…"), fontSize = 15.sp) },
                maxLines = 5,
                shape = RoundedCornerShape(18.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.55f),
                    unfocusedBorderColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.10f),
                ),
            )
            Spacer(Modifier.width(8.dp))
            Button(
                onClick = { if (streaming) onStop() else onSend() },
                enabled = streaming || canSend,
                modifier = Modifier.height(54.dp).widthIn(min = 72.dp),
                shape = RoundedCornerShape(18.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                ),
            ) {
                Text(if (streaming) L("停止","Stop") else L("发送","Send"), fontSize = 14.sp)
            }
        }
    }
}


