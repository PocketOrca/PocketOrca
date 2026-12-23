package com.pocketorca.bot.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pocketorca.bot.core.Settings
import com.pocketorca.bot.core.editActive
import com.pocketorca.bot.core.web.WebLookupError
import com.pocketorca.bot.core.web.engines.GenericEndpointEngine
import kotlin.math.roundToInt

/**
 * 设置面板（vc55 §3 重排）：常用项在上（主题色→字号→字色→背景→联网→Mock→深色→毛玻璃），
 * 模型配置与记忆收进「高级选项」折叠组；上下文窗口输入的「本地草稿+仅合法值落库+当前生效提示」随迁不丢。
 */
@Composable
fun SettingsPanel(
    settings: Settings,
    models: List<String>,
    fetching: Boolean,
    fetchError: String,
    onFetchModels: () -> Unit,
    onUpdate: (Settings) -> Unit,
    /** vc56 三端点：切槽（AppRoot 侧负责镜像同步 + 清模型列表重拉）。 */
    onSwitchEndpoint: (Int) -> Unit = {},
    onDismiss: () -> Unit,
    onOpenMemory: () -> Unit,
) {
    var modelMenu by remember { mutableStateOf(false) }
    var advOpen by remember { mutableStateOf(false) }
    // vc70b：展开高级选项时自动滚动，让「高级选项」行贴到面板顶部
    val scrollState = rememberScrollState()
    var viewportTop by remember { mutableFloatStateOf(0f) }
    var advRowTop by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(advOpen) {
        if (advOpen) {
            withFrameNanos {} // 等一帧让布局/位置捕获就绪
            val delta = (advRowTop - viewportTop) + scrollState.value
            scrollState.animateScrollTo(delta.toInt().coerceAtLeast(0))
        }
    }

    Box(Modifier.fillMaxSize()) {
        Box(
            Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.38f))
                .clickable(onClickLabel = L("关闭设置","Close settings")) { onDismiss() },
        )
        Column(
            modifier = Modifier
                .fillMaxHeight()
                .width(340.dp)
                .align(Alignment.CenterEnd)
                .glassSurface(
                    glass = settings.glass,
                    shape = RoundedCornerShape(topStart = 26.dp, bottomStart = 26.dp),
                    tint = MaterialTheme.colorScheme.surface,
                ),
        ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(scrollState)
                .onGloballyPositioned { viewportTop = it.positionInWindow().y }
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(L("设置","Settings"), fontSize = 17.sp, color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.weight(1f))
                Box(
                    Modifier
                        .defaultMinSize(minWidth = 44.dp, minHeight = 44.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .clickable { onDismiss() },
                    contentAlignment = Alignment.Center,
                ) { Text("✕", fontSize = 16.sp, color = MaterialTheme.colorScheme.onSurface) }
            }

            // ── 常用：主题色 ──
            Label(L("主题色（左右滑动）","Accent color (swipe)"))
            val accents = AccentPalette.all
            val selIndex = accents.indexOfFirst { it.id == settings.accent }.coerceAtLeast(0)
            val accentRow = rememberLazyListState()
            LaunchedEffect(settings.accent) {
                accentRow.animateScrollToItem((selIndex - 1).coerceAtLeast(0))
            }
            LazyRow(
                state = accentRow,
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                contentPadding = PaddingValues(horizontal = 2.dp, vertical = 2.dp),
            ) {
                itemsIndexed(accents) { _, accent ->
                    val selected = settings.accent == accent.id
                    val dot by animateDpAsState(if (selected) 36.dp else 26.dp, label = "dot")
                    Box(
                        modifier = Modifier
                            .size(42.dp)
                            .clip(CircleShape)
                            .clickable(onClickLabel = L("主题色 ","Accent ") + accent.display()) {
                                onUpdate(settings.copy(accent = accent.id))
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(dot)
                                .clip(CircleShape)
                                .border(
                                    2.dp,
                                    if (selected) MaterialTheme.colorScheme.onSurface.copy(alpha = 0.85f) else Color.Transparent,
                                    CircleShape,
                                )
                                .padding(3.dp)
                                .clip(CircleShape)
                                .background(accent.seed),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (selected) Text("✓", fontSize = 12.sp, color = Color.White)
                        }
                    }
                }
            }
            Text(
                "${accents[selIndex].display()} · " + L("共 ${accents.size} 套", "${accents.size} themes"),
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            // ── 常用：文字大小 ──
            Label(L("文字大小","Text size"))
            var dragSize by remember(settings.fontSize) { mutableFloatStateOf(settings.fontSize.toFloat()) }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("A", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Slider(
                    value = dragSize,
                    onValueChange = { dragSize = it },
                    onValueChangeFinished = {
                        val v = dragSize.roundToInt()
                        if (v != settings.fontSize) onUpdate(settings.copy(fontSize = v))
                    },
                    valueRange = 12f..40f,
                    modifier = Modifier.weight(1f).padding(horizontal = 10.dp),
                )
                Text("A", fontSize = 24.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text(
                "${dragSize.roundToInt()} sp",
                fontSize = maxOf(11, dragSize.roundToInt()).sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            // ── 常用：文字颜色 ──
            Label(L("文字颜色","Text color"))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FontColorOptions.forEach { opt ->
                    ChoiceChip(
                        label = opt.display(),
                        selected = settings.fontColor == opt.id,
                        dot = messageTextColor(opt.id),
                        onClick = { onUpdate(settings.copy(fontColor = opt.id)) },
                    )
                }
            }

            // ── 常用：背景样式（vc55 补遗：重排清单原漏此项，随迁保留） ──
            Label(L("背景","Background"))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                BgStyleOptions.forEach { opt ->
                    ChoiceChip(
                        label = opt.display(),
                        selected = settings.bgStyle == opt.id,
                        onClick = { onUpdate(settings.copy(bgStyle = opt.id)) },
                    )
                }
            }

            Spacer(Modifier.height(6.dp))
            SwitchRow(
                title = L("联网搜索","Web search"),
                checked = settings.webSearch,
                onCheckedChange = { onUpdate(settings.copy(webSearch = it)) },
            )
            SwitchRow(
                title = L("深色模式","Dark mode"),
                checked = settings.dark,
                onCheckedChange = { onUpdate(settings.copy(dark = it)) },
            )
            SwitchRow(
                title = L("毛玻璃特效","Glass effect"),
                checked = settings.glass,
                onCheckedChange = { onUpdate(settings.copy(glass = it)) },
            )

            Spacer(Modifier.height(6.dp))
            Label(L("语言 / Language", "Language / 语言"))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                LanguageOptions.forEach { opt ->
                    ChoiceChip(
                        label = opt.display(),
                        selected = settings.language == opt.id,
                        onClick = { onUpdate(settings.copy(language = opt.id)) },
                    )
                }
            }

            Spacer(Modifier.height(4.dp))
            HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))

            // ── 高级选项折叠组：接口地址 / 模型 / Mock / 搜索端点 / 上下文窗口 / 记忆 ──
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClickLabel = L("高级选项","Advanced")) { advOpen = !advOpen }
                    .onGloballyPositioned { advRowTop = it.positionInWindow().y }
                    .padding(vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(L("高级选项","Advanced"), fontSize = 15.sp, color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.weight(1f))
                Text(if (advOpen) "▾" else "▸", fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            AnimatedVisibility(visible = advOpen) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant)
                    // ── vc56 三端点槽位：三选一切换，输入框只编辑当前活动槽 ──
                    Label(L("接口地址（三选一）","Endpoints (up to 3)"))
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        for (i in 0 until 3) {
                            val active = i == settings.activeEndpoint
                            val ep = settings.endpoints.getOrNull(i)
                            val label = ep?.label?.ifBlank { L("地址","Endpoint ") + "${i + 1}" } ?: L("地址","Endpoint ") + "${i + 1}"
                            Box(
                                Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(
                                        if (active) MaterialTheme.colorScheme.primary.copy(alpha = 0.22f)
                                        else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                                    )
                                    .clickable { onSwitchEndpoint(i) }
                                    .padding(vertical = 10.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    if (ep == null) label + L("（空）"," (empty)") else label,
                                    fontSize = 12.sp,
                                    maxLines = 1,
                                    color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                )
                            }
                        }
                    }
                    Text(
                        L("点槽位切换接口；下方 Base URL / Key 只改当前选中的槽。未配置的槽先填地址并拉取模型后才能选用。","Tap a slot to switch; Base URL / Key below edit the selected slot. Fill in an endpoint and fetch models before using an empty slot."),
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Label(L("Base URL（OpenAI 兼容）","Base URL (OpenAI-compatible)"))
                    OutlinedTextField(
                        value = settings.baseUrl,
                        onValueChange = { onUpdate(settings.editActive(baseUrl = it)) },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        placeholder = { Text("http://192.168.1.213:8080/v1", fontSize = 13.sp) },
                        shape = RoundedCornerShape(10.dp),
                    )

                    Label(L("API Key（可空）","API Key (optional)"))
                    OutlinedTextField(
                        value = settings.apiKey,
                        onValueChange = { onUpdate(settings.editActive(apiKey = it)) },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        shape = RoundedCornerShape(10.dp),
                    )

                    Button(
                        onClick = onFetchModels,
                        enabled = !fetching,
                        shape = RoundedCornerShape(10.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.surfaceVariant,
                            contentColor = MaterialTheme.colorScheme.onSurface,
                        ),
                    ) {
                        Text(if (fetching) L("拉取中…","Fetching…") else L("拉取模型列表","Fetch models"), fontSize = 13.sp)
                    }
                    if (fetchError.isNotBlank()) {
                        Text(fetchError, fontSize = 12.sp, color = MaterialTheme.colorScheme.error)
                    }

                    Label(L("模型","Model"))
                    Box {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))
                                .clickable { modelMenu = true }
                                .padding(vertical = 12.dp, horizontal = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                settings.model.ifBlank { if (models.isEmpty()) L("未选择（先拉取）","None (fetch first)") else L("未选择","None") },
                                fontSize = 14.sp,
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.weight(1f),
                            )
                            Text("▾", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        DropdownMenu(expanded = modelMenu, onDismissRequest = { modelMenu = false }) {
                            if (models.isEmpty()) {
                                DropdownMenuItem(text = { Text(L("暂无模型，先拉取","No models — fetch first"), fontSize = 13.sp) }, onClick = { modelMenu = false })
                            }
                            models.forEach { id ->
                                DropdownMenuItem(
                                    text = { Text(id, fontSize = 13.sp) },
                                    onClick = {
                                        onUpdate(settings.copy(model = id))
                                        modelMenu = false
                                    },
                                )
                            }
                        }
                    }

                    SwitchRow(
                        title = L("Mock 模式（断网演示）","Mock mode (offline demo)"),
                        checked = settings.useMock,
                        onCheckedChange = { onUpdate(settings.copy(useMock = it)) },
                    )

                    Label(L("自定义搜索端点（可空）","Custom search endpoint (optional)"))
                    val epValue = settings.searchEndpoint.trim()
                    val epError = if (epValue.isEmpty()) null else try {
                        GenericEndpointEngine.validate(epValue)
                        null
                    } catch (e: WebLookupError) {
                        e.message
                    }
                    OutlinedTextField(
                        value = settings.searchEndpoint,
                        onValueChange = { onUpdate(settings.copy(searchEndpoint = it)) },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        placeholder = { Text("https://api.bochaai.com/v1/web-search", fontSize = 13.sp) },
                        shape = RoundedCornerShape(10.dp),
                        isError = epError != null,
                        supportingText = {
                            if (epError != null) {
                                Text(epError, fontSize = 11.sp, color = MaterialTheme.colorScheme.error)
                            }
                        },
                    )
                    Label(L("端点 Key（可空）","Endpoint key (optional)"))
                    OutlinedTextField(
                        value = settings.searchEndpointKey,
                        onValueChange = { onUpdate(settings.copy(searchEndpointKey = it)) },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        shape = RoundedCornerShape(10.dp),
                    )

                    Label(L("上下文窗口（token）","Context window (tokens)"))
                    // 真机事故（1213）：value 直接绑 settings.contextWindow 且每次输入都 coerceIn，
                    // 删一个字符 → 空 → 0 → 立刻被拉回 2048，等于输入框没法编辑。改为本地草稿 + 只在合法时落库。
                    var ctxText by remember { mutableStateOf(settings.contextWindow.toString()) }
                    LaunchedEffect(settings.contextWindow) {
                        if (ctxText.toIntOrNull() != settings.contextWindow) ctxText = settings.contextWindow.toString()
                    }
                    val ctxValid = ctxText.toIntOrNull()?.let { it == 0 || it in 2048..131072 } == true
                    OutlinedTextField(
                        value = ctxText,
                        onValueChange = { v ->
                            ctxText = v.filter { it.isDigit() }.take(7)
                            val n = ctxText.toIntOrNull()
                            if (n != null && (n == 0 || n in 2048..131072)) onUpdate(settings.copy(contextWindow = n))
                        },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        isError = !ctxValid,
                        supportingText = {
                            Text(
                                when {
                                    !ctxValid -> L("填 0 = 自动，或 2048–131072 的具体值","0 = auto, or 2048–131072")
                                    settings.contextWindow == 0 -> L("当前生效：自动（跟随模型窗口；解析不到就不裁剪）","Active: auto (model window; no trimming if unknown)")
                                    else -> L("当前生效：","Active: ") + "${settings.contextWindow}" + L("（手动，超出会裁剪旧对话）"," (manual, older turns trimmed)")
                                },
                                fontSize = 11.sp,
                            )
                        },
                        placeholder = { Text(L("0 = 自动（推荐）","0 = auto (recommended)"), fontSize = 13.sp) },
                        shape = RoundedCornerShape(10.dp),
                    )

                    HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onOpenMemory() }
                            .padding(vertical = 10.dp),
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(L("记忆","Memory"), fontSize = 15.sp, color = MaterialTheme.colorScheme.onSurface)
                            Text(
                                L("事实 / 原文 / 技能三层，BC 模块接入","Facts / raw chat / skills"),
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Text("›", fontSize = 18.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }

                    Spacer(Modifier.height(6.dp))
                    Text(
                        L("设置保存在本机。默认端点指向 VM .213:8080（35B）。","Settings are stored locally."),
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            }

            // ── 页脚固定在面板底部，不随滚动出面板 ──
            HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f))
            Spacer(Modifier.height(6.dp))
            val uriHandler = LocalUriHandler.current
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 18.dp, end = 18.dp, bottom = 10.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    "www.pocketorca.com",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.clickable(onClickLabel = L("官网","Website")) { uriHandler.openUri("https://pocketorca.com") },
                )
                Text(
                    "PocketOrca v$AppVersionName",
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun Label(text: String) {
    Text(text, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurface)
}

@Composable
private fun ChoiceChip(
    label: String,
    selected: Boolean,
    dot: Color? = null,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(10.dp)
    Row(
        modifier = Modifier
            .clip(shape)
            .background(
                if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.22f)
                else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
            )
            .border(
                1.dp,
                if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.7f) else Color.Transparent,
                shape,
            )
            .clickable(onClickLabel = label) { onClick() }
            .padding(horizontal = 10.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (dot != null) {
            Box(Modifier.size(10.dp).clip(CircleShape).background(dot))
            Spacer(Modifier.width(6.dp))
        }
        Text(
            label,
            fontSize = 12.sp,
            color = if (selected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun SwitchRow(title: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
