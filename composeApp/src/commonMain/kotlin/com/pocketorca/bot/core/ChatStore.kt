package com.pocketorca.bot.core

import com.pocketorca.bot.ui.L

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** 会话状态（对应 web 端 stores/chat.ts）。 */
data class ChatState(
    val conversations: List<Conversation> = emptyList(),
    val currentId: String? = null,
    val input: String = "",
    val streaming: Boolean = false,
    val error: String = "",
    val stats: String = "",
    /** 工具活动行（如「⟡ calc(...)」）；流式时展示最近 3 条，结束清空（P2-3：并行调用都可见）。 */
    val toolLines: List<String> = emptyList(),
    /**
     * UI 批次 2（1218）§3：消息 id → 本轮联网来源表。仅内存态（重启/历史会话缺失映射 →
     * 角标降级为普通文本 + linkify，任务书允许）。key=助手消息 id。
     */
    val citations: Map<Long, List<CitationSource>> = emptyMap(),
    /** vc59 引用：待发送的引用原文（点「引用」后整条消息全文进这里，发送时挂到新 user 消息上并清空）。 */
    val quote: String = "",
) {
    val current: Conversation? get() = conversations.firstOrNull { it.id == currentId }
    val messages: List<ChatMessage> get() = current?.messages ?: emptyList()
}

/**
 * 会话状态机 + 编排（对应 stores/chat.ts + stores/controller.ts）。
 * 规则与 web 端一致：一次一个流；首条消息定标题（前 20 字）；切换会话即停流。
 */
class ChatStore(
    private val scope: CoroutineScope,
    private val serviceFor: (Settings) -> ChatService,
    private val onChange: (List<Conversation>) -> Unit = {},
    /** 消息落库/落盘回调（原文层）：cid, role("user"/"assistant"), text。 */
    private val onMessage: (String, String, String) -> Unit = { _, _, _ -> },
    /** P0-2(1214)：会话切换/新建回调（cid）—— 清该会话的注入冻结 + 提升记忆段。 */
    private val onSessionChange: (String) -> Unit = {},
) {
    private val _state = MutableStateFlow(ChatState())
    val state: StateFlow<ChatState> = _state.asStateFlow()

    private var job: Job? = null
    private var nextId = 1L

    /**
     * 流式吐字缓冲。SSE delta 成块到达（本地模型一次几十字），直贴文本会"跳块"。
     * 网络侧只把 delta 塞进 Channel，pump 协程每帧(~16ms)按节奏切片追加到 state，
     * 输出节奏因此与网络到达粒度解耦。仅 pump 与收尾逻辑访问这个 StringBuilder。
     */
    private val pending = StringBuilder()

    /** 启动时装载历史会话；无则新建一个空会话（与 web 端首次使用行为一致）。 */
    fun load(saved: List<Conversation>) {
        if (saved.isEmpty()) {
            newChat()
        } else {
            _state.update { s ->
                s.copy(conversations = saved, currentId = saved.first().id, error = "", stats = "")
            }
            nextId = (saved.flatMap { it.messages }.maxOfOrNull { it.id } ?: 0L) + 1
        }
    }

    fun onInput(value: String) {
        _state.update { it.copy(input = value) }
    }

    /** vc59 引用：记录待发送的引用原文（整条消息全文，不截断）。 */
    fun setQuote(text: String) {
        _state.update { it.copy(quote = text) }
    }

    fun clearQuote() {
        _state.update { it.copy(quote = "") }
    }

    fun clearError() {
        _state.update { it.copy(error = "") }
    }

    fun newChat() {
        stop()
        val now = nowMillis()
        val conv = Conversation(
            id = "conv_${now}_${(nextId++).toString(36)}",
            title = L("新对话","New chat"),
            messages = emptyList(),
            createdAt = now,
            updatedAt = now,
        )
        _state.update { it.copy(conversations = listOf(conv) + it.conversations, currentId = conv.id, error = "", stats = "", input = "", quote = "") }
        persist()
        onSessionChange(conv.id)
    }

    fun switchTo(id: String) {
        if (_state.value.currentId == id) return
        stop()
        _state.update { it.copy(currentId = id, error = "", stats = "", quote = "") }
        onSessionChange(id)
    }

    fun send(settings: Settings) {
        val st = _state.value
        val text = st.input.trim()
        if (text.isEmpty() || st.streaming) return
        val conv = st.current ?: return
        if (!settings.canSend) {
            _state.update { it.copy(error = L("未配置模型：请在设置里拉取模型，或打开 Mock 模式","No model configured: fetch a model in Settings, or enable Mock mode")) }
            return
        }
        val quote = st.quote
        val firstMessage = conv.messages.none { it.role == Role.USER }
        val history = conv.messages.filter { !it.streaming } +
            ChatMessage(nextId++, Role.USER, text, quote = quote, done = true)
        val botId = nextId++
        val withBot = history + ChatMessage(botId, Role.ASSISTANT, "", streaming = true)
        _state.update { s ->
            s.copy(
                conversations = s.conversations.map {
                    if (it.id == conv.id) it.copy(
                        messages = withBot,
                        title = if (firstMessage) titleOf(text) else it.title,
                        updatedAt = nowMillis(),
                    ) else it
                },
                input = "",
                quote = "",
                streaming = true,
                error = "",
                stats = "",
                toolLines = emptyList(),
            )
        }
        persist()
        runCatching { onMessage(conv.id, "user", text) }
        streamInto(conv.id, botId, expandQuotesForModel(history), settings)
    }

    /** 重新生成：截断到第 i 条 assistant 之前的最后一条 user，重发。 */
    fun regen(index: Int, settings: Settings) {
        val st = _state.value
        if (st.streaming) return
        val conv = st.current ?: return
        val upTo = conv.messages.take(index)
        val cut = upTo.indexOfLast { it.role == Role.USER }
        if (cut < 0) return
        val history = upTo.take(cut + 1)
        val botId = nextId++
        val withBot = history + ChatMessage(botId, Role.ASSISTANT, "", streaming = true)
        _state.update { s ->
            s.copy(
                conversations = s.conversations.map {
                    if (it.id == conv.id) it.copy(messages = withBot, updatedAt = nowMillis()) else it
                },
                streaming = true,
                error = "",
                stats = "",
            )
        }
        persist()
        streamInto(conv.id, botId, expandQuotesForModel(history), settings)
    }

    /** vc59 用户气泡「重新发送」：截断到该条 user（含）并按原样重跑，其后消息全部丢弃。 */
    fun resendUser(index: Int, settings: Settings) {
        val st = _state.value
        if (st.streaming) return
        val conv = st.current ?: return
        val target = conv.messages.getOrNull(index) ?: return
        if (target.role != Role.USER) return
        val history = conv.messages.take(index + 1)
        val botId = nextId++
        val withBot = history + ChatMessage(botId, Role.ASSISTANT, "", streaming = true)
        _state.update { s ->
            s.copy(
                conversations = s.conversations.map {
                    if (it.id == conv.id) it.copy(messages = withBot, updatedAt = nowMillis()) else it
                },
                streaming = true,
                error = "",
                stats = "",
            )
        }
        persist()
        streamInto(conv.id, botId, expandQuotesForModel(history), settings)
    }

    fun stop() {
        job?.cancel()
        job = null
        _state.update { s ->
            s.copy(
                conversations = s.conversations.map { conv ->
                    if (conv.id != s.currentId) conv else conv.copy(
                        messages = conv.messages.map { m -> if (m.streaming) m.copy(streaming = false, done = true) else m },
                    )
                },
                streaming = false,
                toolLines = emptyList(),
            )
        }
        persist()
    }

    private fun streamInto(convId: String, botId: Long, history: List<ChatMessage>, settings: Settings) {
        val t0 = nowMillis()
        var firstMs: Long? = null
        var chunks = 0
        var stopped = false
        AppLog.mark("send: start model=${settings.model} base=${settings.baseUrl} msgs=${history.size}")
        pending.setLength(0)
        job = scope.launch {
            // 网络 delta 与吐字节奏解耦：collector 只投递，pump 按帧切字
            val feed = Channel<String>(Channel.UNLIMITED)
            val pump = launch { pumpLoop(feed, convId, botId) }
            var failed: String? = null
            try {
                val service = serviceFor(settings)
                AppLog.mark("send: service=${service::class.simpleName}")
                service.stream(history, settings, convId).collect { ev ->
                    when (ev) {
                        is ChatEvent.Delta -> {
                            if (firstMs == null) {
                                firstMs = nowMillis() - t0
                                AppLog.mark("send: first delta len=${ev.text.length}")
                            }
                            chunks++
                            feed.trySend(ev.text)
                        }
                        is ChatEvent.Tool -> _state.update { it.copy(toolLines = (it.toolLines + ev.line).takeLast(3)) }
                        is ChatEvent.Sources ->
                            // 挂到当前流式助手消息（Sources 只在联网素材到手后、终答完成前发出）
                            _state.update { s ->
                                val botId = s.messages.lastOrNull { m -> m.role == Role.ASSISTANT }?.id ?: botId
                                s.copy(citations = s.citations + (botId to ev.list))
                            }
                    }
                }
            } catch (e: CancellationException) {
                stopped = true
                throw e
            } catch (e: Throwable) {
                // Catch Throwable 而非 Exception：NoClassDefFoundError / OOM 等 Error 不接住就是闪退
                AppLog.mark("send: FAILED ${e::class.simpleName}: ${e.message}")
                failed = L("调用失败：","Call failed: ") + "${e.message ?: e::class.simpleName ?: L("未知错误","unknown")}"
            } finally {
                feed.close()
                if (failed == null) {
                    // 正常/停止：等 pump 把缓冲吐完（停止时 pump 已被取消，改用立即补齐）
                    runCatching { pump.join() }
                    flushPending(convId, botId)
                } else {
                    pump.cancel()
                    pending.setLength(0) // 异常不补尾部：错误文案要说清楚，不能混在残句后面
                    fail(convId, botId, failed)
                }
                AppLog.mark("send: finish chunks=$chunks stopped=$stopped")
                finish(convId, botId, firstMs, chunks, nowMillis() - t0, stopped)
                job = null
            }
        }
    }

    /**
     * 吐字泵：每 ~16ms 从缓冲切一小段写进 state。
     * 速率随积压自适应（积压越多越快），收流后快追平，保证不拖尾；
     * 句末/换行处轻微停顿，让节奏像"在写字"而不是"在刷屏"。
     */
    private suspend fun pumpLoop(feed: Channel<String>, convId: String, botId: Long) {
        var carry = 0.0
        var holdUntil = 0L
        while (true) {
            while (true) {
                val r = feed.tryReceive()
                if (r.isSuccess) pending.append(r.getOrThrow()) else break
            }
            if (pending.isEmpty()) {
                if (feed.isClosedForReceive) return
                carry = 0.0
                delay(16)
                continue
            }
            val now = nowMillis()
            if (now < holdUntil) {
                delay(16)
                continue
            }
            val backlog = pending.length
            val perSec = when {
                feed.isClosedForReceive -> 900.0 // 收流后不再"等"，几百毫秒内追平
                backlog > 600 -> 300.0           // 远端一次吐大块时快速跟上
                backlog > 200 -> 130.0
                else -> 52.0                     // 常态：约 52 字/秒
            }
            carry += perSec * 0.016
            var n = carry.toInt()
            if (n <= 0) {
                delay(16)
                continue
            }
            carry -= n
            n = minOf(n, backlog)
            // 按"字"切，代理对（emoji）不拆半
            var i = 0
            var taken = 0
            while (i < pending.length && taken < n) {
                i += if (pending[i].isHighSurrogate() && i + 1 < pending.length) 2 else 1
                taken++
            }
            val slice = pending.substring(0, i)
            pending.delete(0, i)
            holdUntil = when (slice.lastOrNull()) {
                '。', '！', '？', '；', '\n' -> now + 70
                '，', '、', '：', '…' -> now + 28
                else -> 0L
            }
            appendText(convId, botId, slice)
            delay(16)
        }
    }

    /** 停止/收尾时把缓冲里剩下的立刻补齐，避免"少了半句"。 */
    private fun flushPending(convId: String, botId: Long) {
        if (pending.isEmpty()) return
        val rest = pending.toString()
        pending.setLength(0)
        appendText(convId, botId, rest)
    }

    private fun appendText(convId: String, botId: Long, delta: String) {
        if (delta.isEmpty()) return
        _state.update { s ->
            s.copy(conversations = s.conversations.map { conv ->
                if (conv.id != convId) conv else conv.copy(messages = conv.messages.map { m ->
                    if (m.id == botId) m.copy(text = m.text + delta) else m
                })
            })
        }
    }

    private fun fail(convId: String, botId: Long, message: String) {
        _state.update { s ->
            s.copy(
                conversations = s.conversations.map { conv ->
                    if (conv.id != convId) conv else conv.copy(messages = conv.messages.map { m ->
                        // 有空泡就填错误文案，绝不静默留空
                        if (m.id == botId) m.copy(text = m.text.ifBlank { message }, done = true) else m
                    })
                },
                error = message,
                toolLines = emptyList(),
            )
        }
    }

    private fun finish(convId: String, botId: Long, firstMs: Long?, chunks: Int, wallMs: Long, stopped: Boolean) {
        val botText = _state.value.conversations.firstOrNull { it.id == convId }
            ?.messages?.firstOrNull { it.id == botId }?.text.orEmpty()
        _state.update { s ->
            s.copy(
                conversations = s.conversations.map { conv ->
                    if (conv.id != convId) conv else conv.copy(
                        messages = conv.messages.map { m ->
                            if (m.id == botId) m.copy(streaming = false, done = true) else m
                        },
                        updatedAt = nowMillis(),
                    )
                },
                streaming = false,
                stats = formatStats(chunks, firstMs, wallMs, stopped),
                toolLines = emptyList(),
            )
        }
        // P0-4(1214)：界面可见 = 库里有。停止留下的残句 UI 也是残句，一致即正确
        if (botText.isNotBlank()) runCatching { onMessage(convId, "assistant", botText) }
        persist()
    }

    private fun persist() {
        onChange(_state.value.conversations)
    }
}

/**
 * vc59 引用消息 → 模型侧历史：把 quote 展开为紧贴其前的独立 user 块（【引用消息】+ 全文），
 * 用户原话仍留在末条 user 原文位置。
 * 这样确定性短路（时间/便签/记住/联网意图）读到的 `lastUser` 仍是用户这句提问本身，不被引用正文带跑；
 * 仅影响送给 model 的列表，不改变会话里存的消息（msg.text 存储的始终是用户输入原文）。
 */
internal fun expandQuotesForModel(messages: List<ChatMessage>): List<ChatMessage> = buildList {
    for (m in messages) {
        if (m.role == Role.USER && m.quote.isNotBlank()) {
            add(ChatMessage(-m.id, Role.USER, "【引用消息】\n" + m.quote, done = true))
        }
        add(m)
    }
}
