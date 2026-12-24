package com.pocketorca.bot.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pocketorca.bot.core.editActive
import com.pocketorca.bot.core.Settings

/**
 * vc76 欢迎引导（首启 onboarding，纯 commonMain / iOS 通用）：
 * 页 1 = 虎鲸 logo + 语言 + 主题色 + 继续/跳过；
 * 页 2 = PocketOrca-LLM 入口（平台能力位，iOS 隐藏）→ 或 → API 地址/Key + 模型 → 继续/跳过。
 * 过渡期定位：v0.2 内置模型上线后本页退化为设置页入口，组件保持可复用。
 * i18n 铁律：预设选项用现成 double-field（LanguageOptions/AccentPalette），文案全部 L() 现取。
 */

/** API 地址默认值（本机 llama-server 惯例端口）。 */
const val DEFAULT_API_BASE = "http://127.0.0.1:8080/v1"

@Composable
fun OnboardingRoute(
    settings: Settings,
    models: List<String>,
    fetching: Boolean,
    fetchError: String,
    onUpdate: (Settings) -> Unit,
    onFetchModels: () -> Unit,
    onFinish: () -> Unit,
) {
    var step by remember { mutableStateOf(0) }
    val canLaunchLlm = rememberLlmAppStatus()
    val launchLlm = rememberLaunchOrcaLlmApp()

    // 返回键：API 配置页回欢迎页；欢迎页交系统退出
    SystemBackHandler(enabled = step == 1) { step = 0 }

    Box(Modifier.fillMaxSize()) {
        // 主题色即选即变：背景特效吃主题色板，选色卡全局重着色本身就是预览动效
        ThemeBackground(settings.bgStyle)
        AnimatedContent(
            targetState = step,
            transitionSpec = {
                if (targetState > initialState) {
                    (slideInHorizontally(tween(320)) { it / 3 } + fadeIn(tween(320))) togetherWith
                        (slideOutHorizontally(tween(260)) { -it / 3 } + fadeOut(tween(200)))
                } else {
                    (slideInHorizontally(tween(320)) { -it / 3 } + fadeIn(tween(320))) togetherWith
                        (slideOutHorizontally(tween(260)) { it / 3 } + fadeOut(tween(200)))
                }
            },
            label = "onboard-step",
        ) { s ->
            when (s) {
                0 -> WelcomePage(settings, onUpdate, onContinue = { step = 1 }, onSkip = onFinish)
                else -> ApiConfigPage(
                    settings = settings,
                    models = models,
                    fetching = fetching,
                    fetchError = fetchError,
                    canLaunchLlm = canLaunchLlm,
                    launchLlm = launchLlm,
                    onUpdate = onUpdate,
                    onFetchModels = onFetchModels,
                    onContinue = onFinish,
                )
            }
        }
    }
}

// ── 页 1：欢迎 ─────────────────────────────────────────────────────────────

@Composable
private fun WelcomePage(
    settings: Settings,
    onUpdate: (Settings) -> Unit,
    onContinue: () -> Unit,
    onSkip: () -> Unit,
) {
    // 入场：logo 缩放浮现 → 字标 → 表单 staggered 依次浮现
    var entered by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { entered = true }
    val logoAlpha by animateFloatAsState(if (entered) 1f else 0f, tween(700), label = "logoA")
    val logoScale by animateFloatAsState(if (entered) 1f else 0.86f, tween(700), label = "logoS")
    val formAlpha by animateFloatAsState(if (entered) 1f else 0f, tween(500, delayMillis = 250), label = "formA")

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 26.dp)
            .padding(top = 48.dp, bottom = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Spacer(Modifier.height(26.dp))
        Box(Modifier.alpha(logoAlpha).scale(logoScale)) {
            OrcaMark(132.dp)
        }
        Spacer(Modifier.height(6.dp))
        Text(
            "PocketOrca",
            fontFamily = BrandFont,
            fontSize = 34.sp,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onBackground,
            modifier = Modifier.alpha(logoAlpha),
        )
        Text(
            L("您的智能随身小助手", "Your smart pocket companion"),
            fontSize = 13.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.alpha(logoAlpha).padding(top = 4.dp),
        )
        // 与字标保持统一行距的间隔（vc77：面板不再贴着标语）
        Spacer(Modifier.height(26.dp).alpha(logoAlpha))

        Column(
            Modifier
                .fillMaxWidth()
                .alpha(formAlpha)
                .glassSurface(glass = settings.glass, shape = RoundedCornerShape(22.dp))
                .padding(18.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Label(L("语言 / Language", "语言 / Language"))
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                LanguageOptions.forEach { opt ->
                    Box(Modifier.padding(horizontal = 4.dp)) {
                        ChoiceChipLite(
                            label = opt.display(),
                            selected = settings.language == opt.id,
                            onClick = { onUpdate(settings.copy(language = opt.id)) },
                        )
                    }
                }
            }

            Label(L("主题色（左右滑动）", "Accent color (swipe)"))
            // 复用设置页的横拉选择器（LazyRow + 选中点放大 + ✓ + 自动滚到选中项）
            val accents = AccentPalette.all
            val selIndex = accents.indexOfFirst { it.id == settings.accent }.coerceAtLeast(0)
            val accentRow = rememberLazyListState()
            LaunchedEffect(settings.accent) {
                accentRow.animateScrollToItem((selIndex - 1).coerceAtLeast(0))
            }
            LazyRow(
                state = accentRow,
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Center,
                contentPadding = PaddingValues(horizontal = 2.dp, vertical = 2.dp),
            ) {
                itemsIndexed(accents) { _, accent ->
                    val selected = settings.accent == accent.id
                    val dot by animateDpAsState(if (selected) 36.dp else 26.dp, label = "obDot")
                    Box(
                        modifier = Modifier
                            .size(42.dp)
                            .clip(CircleShape)
                            .clickable { onUpdate(settings.copy(accent = accent.id)) },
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
        }

        Spacer(Modifier.weight(1f))
        Column(
            Modifier.fillMaxWidth().alpha(formAlpha),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Button(
                onClick = onContinue,
                modifier = Modifier.fillMaxWidth().height(50.dp),
                shape = RoundedCornerShape(14.dp),
            ) {
                Text(L("继续", "Continue"), fontSize = 16.sp)
            }
            TextButton(
                onClick = onSkip,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    L("跳过设置", "Skip setup"),
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

// ── 页 2：API 配置（过渡期页，v0.2 内置模型后退化） ─────────────────────────

@Composable
private fun ApiConfigPage(
    settings: Settings,
    models: List<String>,
    fetching: Boolean,
    fetchError: String,
    canLaunchLlm: LlmAppStatus,
    launchLlm: () -> Boolean,
    onUpdate: (Settings) -> Unit,
    onFetchModels: () -> Unit,
    onContinue: () -> Unit,
) {
    // 本地草稿：地址/Key 先草稿，「继续」一次性落库（避免逐键写 prefs）
    var baseText by remember { mutableStateOf(settings.baseUrl.ifBlank { DEFAULT_API_BASE }) }
    var keyText by remember { mutableStateOf(settings.apiKey) }
    var modelMenu by remember { mutableStateOf(false) }
    var launchHint by remember { mutableStateOf("") }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 26.dp)
            .padding(top = 24.dp, bottom = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            L("连接模型", "Connect a model"),
            fontSize = 20.sp,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onBackground,
        )
        Spacer(Modifier.height(10.dp))

        // ── 上：PocketOrca-LLM 入口（三态：已安装→打开 / 未安装→官网下载 / iOS→隐藏整块） ──
        when (canLaunchLlm) {
            LlmAppStatus.INSTALLED -> {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .glassSurface(glass = settings.glass, shape = RoundedCornerShape(22.dp))
                        .clickable {
                            if (!launchLlm()) launchHint = L("未能打开 PocketOrca-LLM，请手动填 API。", "Couldn't open PocketOrca-LLM — fill in the API manually.")
                        }
                        .padding(vertical = 14.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    OrcaLlmMark(52.dp)
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "PocketOrca-LLM",
                        fontFamily = BrandFont,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        L("✓ 已安装 · 点击打开", "✓ Installed · tap to open"),
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                if (launchHint.isNotBlank()) {
                    Text(launchHint, fontSize = 12.sp, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 6.dp))
                }

                // ── 中：「或」分隔 ──
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.weight(1f).height(1.dp).background(MaterialTheme.colorScheme.outline.copy(alpha = 0.5f)))
                    Text(
                        L("或", "or"),
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 12.dp),
                    )
                    Box(Modifier.weight(1f).height(1.dp).background(MaterialTheme.colorScheme.outline.copy(alpha = 0.5f)))
                }
            }
            LlmAppStatus.NOT_INSTALLED -> {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .glassSurface(glass = settings.glass, shape = RoundedCornerShape(22.dp))
                        .padding(vertical = 14.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    OrcaLlmMark(52.dp)
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "PocketOrca-LLM",
                        fontFamily = BrandFont,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    val uriHandler = LocalUriHandler.current
                    Text(
                        L("未检测到，请到 pocketorca.com 下载最新版", "Not detected — get the latest from pocketorca.com"),
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.primary,
                        textDecoration = TextDecoration.Underline,
                        modifier = Modifier.clickable {
                            runCatching { uriHandler.openUri("https://www.pocketorca.com") }
                        },
                    )
                }
            }
            LlmAppStatus.NOT_SUPPORTED -> { /* iOS：无 LLM app，整块隐藏直接手填 */ }
        }

        // ── 下：三段式单卡（段2 API 凭据 ── 横线 ── 段3 模型），vc78 压缩到一屏内 ──
        Column(
            Modifier.fillMaxWidth().glassSurface(glass = settings.glass, shape = RoundedCornerShape(22.dp)).padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Label(L("API 地址（OpenAI 兼容）", "API URL (OpenAI-compatible)"))
            OutlinedTextField(
                value = baseText,
                onValueChange = { baseText = it },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                placeholder = { Text(DEFAULT_API_BASE, fontSize = 13.sp) },
                shape = RoundedCornerShape(10.dp),
            )
            Label(L("API Key（可空）", "API Key (optional)"))
            OutlinedTextField(
                value = keyText,
                onValueChange = { keyText = it },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                shape = RoundedCornerShape(10.dp),
            )

            HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.4f))

            Label(L("模型", "Model"))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Button(
                    onClick = {
                        // 拉模型前先把草稿落库（fetchModels 读的是 settings 快照）
                        onUpdate(settings.editActive(baseUrl = baseText.trim(), apiKey = keyText))
                        onFetchModels()
                    },
                    enabled = !fetching && baseText.isNotBlank(),
                    shape = RoundedCornerShape(10.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.surfaceVariant,
                        contentColor = MaterialTheme.colorScheme.onSurface,
                    ),
                ) {
                    Text(if (fetching) L("拉取中…", "Fetching…") else L("拉取模型列表", "Fetch models"), fontSize = 13.sp)
                }
                Text(
                    if (fetchError.isNotBlank()) fetchError else "",
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.weight(1f),
                )
            }
            Box {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))
                        .clickable(enabled = models.isNotEmpty()) { modelMenu = true }
                        .padding(vertical = 10.dp, horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        settings.model.ifBlank {
                            if (models.isEmpty()) L("未选择（可拉取或继续）", "None (fetch or continue)")
                            else L("点此选择", "Tap to choose")
                        },
                        fontSize = 14.sp,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f),
                    )
                    Text("▾", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                DropdownMenu(expanded = modelMenu, onDismissRequest = { modelMenu = false }) {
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
        }

        Spacer(Modifier.height(14.dp))
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Button(
                onClick = {
                    // 继续：草稿一次性落库（trim 后空地址=保持原样，不写坏端点）
                    val b = baseText.trim()
                    if (b.isNotBlank()) onUpdate(settings.editActive(baseUrl = b, apiKey = keyText))
                    onContinue()
                },
                modifier = Modifier.fillMaxWidth().height(50.dp),
                shape = RoundedCornerShape(14.dp),
            ) {
                Text(L("完成，开始对话", "Done — start chatting"), fontSize = 16.sp)
            }
            TextButton(onClick = onContinue, modifier = Modifier.fillMaxWidth()) {
                Text(L("跳过配置", "Skip for now"), fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun Label(text: String) {
    Text(text, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurface)
}

/** 引导页轻量 chip（与设置页 ChoiceChip 同观感，独立实现避免私有依赖）。 */
@Composable
private fun ChoiceChipLite(label: String, selected: Boolean, onClick: () -> Unit) {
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
            .clickable { onClick() }
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label,
            fontSize = 13.sp,
            color = if (selected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
