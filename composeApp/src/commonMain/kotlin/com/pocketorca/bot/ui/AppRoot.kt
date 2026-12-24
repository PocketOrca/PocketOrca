package com.pocketorca.bot.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pocketorca.bot.core.AppLang
import com.pocketorca.bot.core.ChatService
import com.pocketorca.bot.core.ChatStore
import com.pocketorca.bot.core.MemoryAdmin
import com.pocketorca.bot.core.Conversation
import com.pocketorca.bot.core.Persistence
import com.pocketorca.bot.core.Settings
import com.pocketorca.bot.core.migrateEndpoints
import com.pocketorca.bot.core.resolveEnglish
import com.pocketorca.bot.core.switchEndpoint
import com.pocketorca.bot.core.syncActive
import com.pocketorca.bot.core.systemPrefersEnglish
import kotlinx.coroutines.launch

private enum class Page { CHAT, MEMORY }

/**
 * 装配层（对应 web 端 ChatRoute 装配部分）：
 * 持久化装载、settings 状态、mock/http 切换、两个抽屉（滑入/滑出动画）与记忆页。
 */
@Composable
fun AppRoot(
    persistence: Persistence,
    serviceFor: (Settings) -> ChatService,
    /** 原文层落库回调（cid, role, text）：把会话消息同步进 bot 自有 chat.db，供 recall_chat 检索。 */
    onMessage: (String, String, String) -> Unit = { _, _, _ -> },
    /** BC-6：启动时把 prefs 里的旧会话一次性回填 chat.db（实现方负责幂等）。 */
    onBackfill: (List<Conversation>) -> Unit = {},
    /** P0-2(1214)：会话切换/新建回调（cid）—— 清注入冻结 + 提升记忆段。 */
    onSessionChange: (String) -> Unit = {},
    /** 记忆页数据与操作（事实/原文/开关/导出清空）；null = 演示模式。 */
    memoryAdmin: MemoryAdmin? = null,
) {
    val scope = rememberCoroutineScope()
    // vc56 三端点：装载即迁移（旧单端点用户种第 0 槽）+ 镜像同步
    var settings by remember { mutableStateOf((persistence.loadSettings() ?: Settings()).migrateEndpoints().syncActive()) }
    var models by remember { mutableStateOf(emptyList<String>()) }
    var fetching by remember { mutableStateOf(false) }
    var fetchError by remember { mutableStateOf("") }
    var showSettings by remember { mutableStateOf(false) }
    var showHistory by remember { mutableStateOf(false) }
    var page by remember { mutableStateOf(Page.CHAT) }
    // vc76 首启引导：新用户（未 onboarded 且从未配过端点）先走欢迎页；老用户（baseUrl 已配置）无感跳过
    var showOnboarding by remember { mutableStateOf(!settings.onboarded && settings.baseUrl.isBlank() && !settings.useMock) }
    // 诊断版：上次未捕获崩溃的现场（堆栈 + 埋点），选中可复制
    var crashText by remember { mutableStateOf(persistence.lastCrash()) }

    val store = remember {
        ChatStore(scope, serviceFor, { list -> persistence.saveConversations(list) }, onMessage, onSessionChange)
    }
    // i18n Beta：settings 装载/变更的唯一语言写入点（core 触发词与 UI 文案都吃这一个开关）
    fun applyLang(s: Settings) {
        AppLang.english = resolveEnglish(s.language, systemPrefersEnglish())
    }
    applyLang(settings)
    LaunchedEffect(Unit) {
        val saved = persistence.loadConversations()
        store.load(saved)
        // BC-6：一次性把 prefs 旧会话回填 chat.db（幂等；失败不阻断启动）
        runCatching { onBackfill(saved) }
    }
    val state by store.state.collectAsState()

    // vc55 §4：返回键先收浮层（历史抽屉 → 设置 → 记忆页），全关才交给系统退出。
    // 记忆页属 page 状态机，同样纳入；不加双击退出提示（任务书定案）。
    SystemBackHandler(enabled = showHistory || showSettings || page == Page.MEMORY) {
        when {
            showHistory -> showHistory = false
            showSettings -> showSettings = false
            page == Page.MEMORY -> page = Page.CHAT
        }
    }

    fun updateSettings(next: Settings) {
        // vc56：写入口统一镜像同步（baseUrl/apiKey 恒等于活动槽），旧读写路径零改动
        val synced = next.migrateEndpoints().syncActive()
        settings = synced
        persistence.saveSettings(synced)
        applyLang(synced)
    }

    fun fetchModels() {
        if (fetching) return
        if (settings.baseUrl.isBlank() && !settings.useMock) return
        fetching = true
        fetchError = ""
        val snapshot = settings
        scope.launch {
            try {
                val ids = serviceFor(snapshot).listModels(snapshot.baseUrl, snapshot.apiKey)
                models = ids
                if (ids.isNotEmpty() && snapshot.model !in ids) {
                    updateSettings(snapshot.copy(model = ids.first()))
                }
            } catch (e: Exception) {
                fetchError = L("拉取模型列表失败：", "Failed to fetch models: ") + "${e.message ?: e::class.simpleName ?: L("未知错误", "unknown error")}"
            } catch (e: Throwable) {
                fetchError = L("拉取模型列表失败（", "Failed to fetch models (") + "${e::class.simpleName}" + L("）：", "): ") + "${e.message ?: ""}"
            } finally {
                fetching = false
            }
        }
    }

    // vc56：启动时拉一次模型列表（顶栏下拉需要）；端点切换/编辑后由调用方显式重拉
    LaunchedEffect(Unit) {
        if (!settings.useMock && settings.baseUrl.isNotBlank()) fetchModels()
    }

    PocketOrcaTheme(dark = settings.dark, accentId = settings.accent) {
        // vc55 §1：safeDrawing 在根部一次性消费（状态栏+导航栏+手势区+IME），
        // 全页受益；consumeWindowInsets 防止 ChatRoute 内层 imePadding 二次吃 IME 造成双倍空隙。
        // 底层先铺 scheme.background，保证状态栏/导航栏条带与主题同色（极光不进条带但不露黑边）。
        Box(
            Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background)
                .safeDrawingPadding()
                .consumeWindowInsets(WindowInsets.safeDrawing)
        ) {
            if (showOnboarding) {
                OnboardingRoute(
                    settings = settings,
                    models = models,
                    fetching = fetching,
                    fetchError = fetchError,
                    onUpdate = ::updateSettings,
                    onFetchModels = ::fetchModels,
                    // 完成/跳过统一收口：落 onboarded + 进主页 + 重拉模型（草稿已在 Onboarding 内落库）
                    onFinish = {
                        updateSettings(settings.copy(onboarded = true))
                        showOnboarding = false
                        fetchModels()
                    },
                )
            } else when (page) {
                Page.MEMORY -> MemoryScreen(admin = memoryAdmin, onBack = { page = Page.CHAT })
                Page.CHAT -> ChatRoute(
                    state = state,
                    settings = settings,
                    onInput = store::onInput,
                    onSend = { store.send(settings) },
                    onStop = store::stop,
                    onNewChat = store::newChat,
                    onOpenHistory = { showHistory = true },
                    onOpenSettings = { showSettings = true },
                    onRegen = { index -> store.regen(index, settings) },
                    onQuote = { text -> store.setQuote(text) },
                    onClearQuote = store::clearQuote,
                    onResend = { index -> store.resendUser(index, settings) },
                    // vc56 顶栏模型下拉：列表来自当前端点 /models，点选即切（下一轮生效，不撕进行中的流）
                    models = models,
                    onPickModel = { id -> updateSettings(settings.copy(model = id)) },
                )
            }

            AnimatedVisibility(
                visible = showHistory,
                enter = slideInHorizontally(animationSpec = tween(260)) { it } + fadeIn(tween(200)),
                exit = slideOutHorizontally(animationSpec = tween(220)) { it } + fadeOut(tween(160)),
            ) {
                HistoryPanel(
                    conversations = state.conversations,
                    currentId = state.currentId,
                    glass = settings.glass,
                    onSelect = store::switchTo,
                    onDismiss = { showHistory = false },
                )
            }

            AnimatedVisibility(
                visible = showSettings,
                enter = slideInHorizontally(animationSpec = tween(260)) { it } + fadeIn(tween(200)),
                exit = slideOutHorizontally(animationSpec = tween(220)) { it } + fadeOut(tween(160)),
            ) {
                SettingsPanel(
                    settings = settings,
                    models = models,
                    fetching = fetching,
                    fetchError = fetchError,
                    onFetchModels = ::fetchModels,
                    onUpdate = ::updateSettings,
                    // vc56 三端点：切槽 → 镜像同步 + 清模型列表重拉（模型名不在新端点时 fetch 内自动回落）
                    onSwitchEndpoint = { index ->
                        updateSettings(settings.switchEndpoint(index))
                        models = emptyList()
                        fetchModels()
                    },
                    onDismiss = { showSettings = false },
                    onOpenMemory = {
                        showSettings = false
                        page = Page.MEMORY
                    },
                )
            }

            if (crashText.isNotBlank()) {
                CrashCard(
                    text = crashText,
                    onDismiss = {
                        persistence.clearCrash()
                        crashText = ""
                    },
                )
            }
        }
    }
}

/**
 * 崩溃现场卡片：诊断版专用，展示上次闪退的堆栈与埋点，可一键复制给开发者。
 */
@Composable
private fun CrashCard(text: String, onDismiss: () -> Unit) {
    val clipboard = LocalClipboardManager.current
    Box(
        Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.6f)),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(18.dp)
                .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(16.dp))
                .padding(14.dp),
        ) {
            Text(
                L("上次闪退记录（诊断版，请复制发我）", "Last crash record (diagnostics — please copy and send)"),
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.error,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text.take(4000),
                fontSize = 10.sp,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 360.dp)
                    .verticalScroll(rememberScrollState()),
            )
            Spacer(Modifier.height(10.dp))
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Button(onClick = { clipboard.setText(AnnotatedString(text)) }) {
                    Text(L("复制全部", "Copy all"), fontSize = 13.sp)
                }
                TextButton(onClick = onDismiss) {
                    Text(L("清除并关闭", "Clear and close"), fontSize = 13.sp)
                }
            }
        }
    }
}
