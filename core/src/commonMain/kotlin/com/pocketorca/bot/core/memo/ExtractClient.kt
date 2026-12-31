package com.pocketorca.bot.core.memo

import com.pocketorca.bot.core.agent.CompactClient
import com.pocketorca.bot.core.agent.SseParse
import com.pocketorca.bot.core.agent.nowMs
import com.pocketorca.bot.core.json.JArr
import com.pocketorca.bot.core.json.JObj
import io.ktor.client.HttpClient
import io.ktor.client.plugins.timeout
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.contentType

/**
 * C 组：事实抽取的一次性非流式请求（旧 memo/ExtractClient.java 135 行，HTTP 换 Ktor）。
 *
 * 与 chat 主链路的区别：不解析 SSE、不带工具、temperature=0（抽取要稳定不要文采）、
 * max_tokens=700（vc245：400 实测长对话必截断）。失败必须返回 error 字符串，
 * 由调用方落到 MemoStore.lastError（BRIEF §3.4）。
 */
object ExtractClient {

    const val CONNECT_MS = 5000

    /** vc244：长对话抽取 prefill+decode；9B@~10t/s 最坏 ~75s，靠 60s 兜底+截断抢救。 */
    /** vc85：9B decode ≈13 t/s，700tok 抽取 ≈54s 贴线 → 60s 上调 20% 余量（LLM 侧教训）。 */
    const val READ_MS = 72000
    const val MAX_TOKENS = 700

    /** 结果：ok=false 时 error 必填。 */
    class Result {
        var ok: Boolean = false
        var content: String = ""
        var error: String = ""
        var status: Int = 0
        var ms: Long = 0
    }

    /** 请求体（可单测）。base 形如 http://127.0.0.1:8080/v1 或完整 .../chat/completions。 */
    fun body(userText: String?, replyText: String?, today: String?, model: String? = null): String {
        return try {
            val root = JObj()
            // vc246：抽取跟主对话走同一 Provider，模型名必须一致——DeepSeek 只认 deepseek-flash /
            // deepseek-v4-pro，硬编码 "local" 会 400 invalid_request_error（记忆页红字实证）。
            val m = (model ?: "").trim().ifEmpty { "local" }
            root.put("model", m)
            root.put("stream", false)
            root.put("temperature", 0)
            root.put("max_tokens", MAX_TOKENS)
            // vc239：Qwen3.5 全系默认 thinking，400 tok 会被 reasoning 烧光、content 为空
            // （vc239 评测实锤）。请求体层关闭，不动全局启动参数（chat 主链路自己要用 reasoning）。
            // 只对本地 llama.cpp 有意义；在线厂商可能因未知字段直接 400，别乱带。
            if (m == "local") {
                val ctk = JObj()
                ctk.put("enable_thinking", false)
                root.put("chat_template_kwargs", ctk)
            }
            val msgs = JArr()
            val sys = JObj()
            sys.put("role", "system")
            sys.put("content", ExtractLogic.SYS)
            msgs.put(sys)
            val usr = JObj()
            usr.put("role", "user")
            usr.put("content", ExtractLogic.buildPrompt(userText, replyText, today))
            msgs.put(usr)
            root.put("messages", msgs)
            root.toString()
        } catch (_: Throwable) {
            ""
        }
    }

    fun endpoint(base: String?): String {
        var b = (base ?: "").trim()
        if (b.isEmpty()) return ""
        if (b.endsWith("/chat/completions")) return b
        if (b.endsWith("/")) b = b.substring(0, b.length - 1)
        return b + "/chat/completions"
    }

    suspend fun run(
        client: HttpClient,
        base: String?,
        bearer: String?,
        userText: String?,
        replyText: String?,
        today: String?,
        model: String? = null,
    ): Result {
        val r = Result()
        val t0 = nowMs()
        try {
            val url = endpoint(base)
            if (url.isEmpty()) {
                r.error = "抽取端点为空"
                return r
            }
            val payload = body(userText, replyText, today, model)
            if (payload.isEmpty()) {
                r.error = "抽取请求体构造失败"
                return r
            }
            val resp = client.post(url) {
                contentType(ContentType.Application.Json)
                if (!bearer.isNullOrEmpty()) header(HttpHeaders.Authorization, "Bearer " + bearer)
                setBody(payload)
                timeout {
                    connectTimeoutMillis = CONNECT_MS.toLong()
                    socketTimeoutMillis = READ_MS.toLong()
                    requestTimeoutMillis = READ_MS.toLong()
                }
            }
            r.status = resp.status.value
            if (r.status != 200) {
                r.error = "HTTP " + r.status + " · " + SseParse.foldClip(resp.bodyAsText(), 200)
                return r
            }
            val content = CompactClient.extractContent(resp.bodyAsText())
            if (content == null) {
                r.error = "响应里没有 choices[0].message.content"
                return r
            }
            r.ok = true
            r.content = content
            return r
        } catch (e: Throwable) {
            r.error = if (e.message != null) e::class.simpleName + ": " + e.message else (e::class.simpleName ?: "Throwable")
            return r
        } finally {
            r.ms = nowMs() - t0
        }
    }
}
