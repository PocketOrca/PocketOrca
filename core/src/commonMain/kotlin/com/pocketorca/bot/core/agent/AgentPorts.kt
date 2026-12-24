package com.pocketorca.bot.core.agent

import com.pocketorca.bot.core.json.JArr
import com.pocketorca.bot.core.json.JObj
import kotlin.concurrent.atomics.AtomicLong
import kotlin.concurrent.atomics.ExperimentalAtomicApi

/**
 * C 组端口平移（旧 agent/AgentPorts 44 + LlmCall 31 + LlmRound 32 + AgentSession 44）。
 *
 * 接口形状逐条保留，三处偏差（记 docs/BC-4-NOTE.md）：
 *  1. SpeechPort 不搬 —— v0.1.0 无语音（用户 1212 拍板），语音属 v0.2 终局；
 *  2. [LlmPort.stream] 由阻塞调用改 suspend —— Ktor 原生挂起，调用方在调度器里跑；
 *  3. [AgentSession.attach] 的取消句柄从 HttpURLConnection 换成 `() -> Unit`，
 *     abort 语义不变：置标记 + 断在途（ktor call.cancel）。
 */
interface LlmPort {
    suspend fun stream(call: LlmCall, session: AgentSession?, sink: Sink?): LlmRound
}

/** 工具名 + JSON 参数 → 工具返回原文（含 ok/isError 包装）。 */
interface ToolPort {
    suspend fun call(name: String, argsJson: String): String
}

/** 每轮请求前就地改写 messages（注入记忆/压缩）；injectBody 供纯聊路径。suspend：内部持锁（旧为 synchronized）。 */
interface MemoryPort {
    suspend fun inject(messages: JArr?)
    suspend fun injectBody(bodyJson: String): String

    /** P0-2(1214)：按作用域（会话 cid）冻结注入块；接口保旧形状，默认退回全局冻结。 */
    suspend fun inject(messages: JArr?, scopeKey: String) = inject(messages)
    suspend fun injectBody(bodyJson: String, scopeKey: String): String = injectBody(bodyJson)
}

/** 流式增量接收端。 */
interface Sink {
    fun onDelta(text: String)
    fun onReasoning(text: String)
}

/** 一次 LLM 流式调用参数（值对象）。 */
class LlmCall(
    val url: String,
    val body: String,
    val bearer: String?,
    /** 读超时：纯聊 960000ms（覆盖 bmoe stall 墙 900s）；工具循环 300000ms（vc78g 用户定 5min）。 */
    val readTimeoutMs: Int,
    /** 非 200 错误体保留字符数：纯聊 400；工具循环 1200。 */
    val errClip: Int,
    /** 日志 tag：纯聊 "chatSSE"；工具循环 "chatAgent"。 */
    val logTag: String?,
    /** true=纯聊：按 chunk 的 usage/timings 汇总 stats。 */
    val plain: Boolean,
    /** true=非 200 时把错误体落日志（工具循环的取证行为）。 */
    val logHttpErrorBody: Boolean,
)

/** 一轮流式请求的汇总结果（正文/思考同时经 Sink 实时派发，这里保留累计副本）。 */
class LlmRound {
    val content = StringBuilder()
    val reasoning = StringBuilder()

    /** 已按 index 对齐拼装的 tool_calls（无工具调用时为空）。 */
    val toolCalls: MutableList<JObj> = ArrayList()

    /** usage.completion_tokens 或 timings.predicted_n。 */
    var tokens: Int = 0

    /** usage.prompt_tokens 或 timings.prompt_n（上下文占用条用；未知为 0）。 */
    var promptTokens: Int = 0

    /** 已派发的正文片数（纯聊无 usage 时的兜底 tok 数）。 */
    var pieces: Int = 0
    var status: Int = 0

    /** 非 null 即失败：HTTP 错误体 / 200 携带的 error.message / 异常摘要。 */
    var error: String? = null
    var firstTokMs: Long = -1

    /** 纯聊口径的 stats JSON（usage/timings 都没出现时为 null）。 */
    var statsJson: String? = null
    var finishReason: String? = null
}

/**
 * 一次聊天会话的状态载体。一个 runner 实例对应一个会话；abort 只影响当前会话；
 * attempt 计数供日志与后续韧性使用。
 */
@OptIn(ExperimentalAtomicApi::class)
class AgentSession {

    val id: Long = SEQ.addAndFetch(1L)
    var aborted: Boolean = false
        private set
    var attempt: Int = 0
        private set

    private var inflight: (() -> Unit)? = null

    fun beginAttempt(): Int {
        attempt++
        return attempt
    }

    /** LlmPort 在请求发出后登记取消句柄；会话结束时 detach。 */
    fun attach(cancel: () -> Unit) {
        if (aborted) {
            runCatching { cancel() }
            return
        }
        inflight = cancel
    }

    fun detach() {
        inflight = null
    }

    /** 用户停止：置标记并断开在途连接（best-effort）。 */
    fun abort() {
        aborted = true
        val c = inflight
        inflight = null
        if (c != null) runCatching { c() }
    }

    private companion object {
        val SEQ = AtomicLong(0L)
    }
}
