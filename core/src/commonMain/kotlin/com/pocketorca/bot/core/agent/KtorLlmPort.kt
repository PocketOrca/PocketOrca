package com.pocketorca.bot.core.agent

import com.pocketorca.bot.core.json.JObj
import com.pocketorca.bot.core.json.parseJson
import io.ktor.client.HttpClient
import io.ktor.client.plugins.timeout
import io.ktor.client.request.header
import io.ktor.client.request.preparePost
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsChannel
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.contentType
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** 毫秒时钟（commonMain 无 System.currentTimeMillis）。 */
internal expect fun nowMs(): Long

/**
 * D 组：唯一的 SSE 流式实现（旧 HttpLlmPort.java 248 行，HTTP 换 Ktor）。
 *
 * 口径逐条对齐 vc221（纯聊与工具循环共用，差异只在 [LlmCall] 的参数）：
 * - connectTimeout 5s；读超时由调用方给（纯聊 960s，工具循环 60s）；
 * - 非 200：error = "HTTP n · <错误体折叠空白后截断>"；工具循环额外 log 2000 字；
 * - 200 携带 error.message 且本轮零正文零工具：error = 该 message，status = 400；
 * - finish_reason=tool_calls 但无 tool_calls：error = 解析失败话术；
 * - 纯聊：每 chunk 用 usage/timings 汇总 stats；返回首字时间；
 * - 用户停止：不再派发增量，异常吞成 aborted（error = null，status = 200）。
 *
 * 行切分不依赖 `readUTF8Line`：自己按字节切，语义照抄 BufferedReader.readLine
 * （\n / \r / \r\n 都算行尾），否则 \r\n 边界会与旧实现产生行为差。
 */
class KtorLlmPort(
    private val client: HttpClient,
    /** 错误体取证日志（旧 android.util.Log）；默认静默，由 app 注入 AppLog。 */
    private val log: (tag: String, msg: String) -> Unit = { _, _ -> },
) : LlmPort {

    override suspend fun stream(call: LlmCall, session: AgentSession?, sink: Sink?): LlmRound {
        val r = LlmRound()
        val t0 = nowMs()
        try {
            return client.preparePost(call.url) {
                contentType(ContentType.Application.Json)
                header(HttpHeaders.Accept, "text/event-stream")
                if (!call.bearer.isNullOrEmpty()) {
                    header(HttpHeaders.Authorization, "Bearer " + call.bearer)
                }
                setBody(call.body)
                // 单次请求覆盖超时：读超时由调用方给（纯聊 960s / 工具循环 60s），
                // 总超时给读超时留 30s 余量（旧实现只有 connect+read 两个超时）
                timeout {
                    connectTimeoutMillis = 5000
                    socketTimeoutMillis = call.readTimeoutMs.toLong()
                    requestTimeoutMillis = call.readTimeoutMs.toLong() + 30_000
                }
            }.execute { resp ->
                process(resp, call, session, sink, r, t0)
            }
        } catch (e: Throwable) {
            // 与旧实现一致：abort 造成的异常不算错误（结构化并发惯例这里让位于行为等价）
            if (call.logTag != null) log(call.logTag, "chat stream fail url=" + call.url)
            if (session != null && session.aborted) {
                r.error = null
                if (r.status == 0) r.status = 200
            } else {
                r.error = describe(e)
                if (r.status == 0) r.status = -1
            }
            return r
        }
    }

    private suspend fun process(
        resp: HttpResponse,
        call: LlmCall,
        session: AgentSession?,
        sink: Sink?,
        r: LlmRound,
        t0: Long,
    ): LlmRound {
        session?.attach { runCatching { resp.call.cancel() } }
        r.status = resp.status.value
        if (r.status != 200) {
            val es = runCatching { resp.bodyAsText() }.getOrDefault("")
            r.error = "HTTP " + r.status + if (es.isEmpty()) "" else " · " + SseParse.foldClip(es, call.errClip)
            if (call.logHttpErrorBody && call.logTag != null) {
                log(call.logTag, "HTTP " + r.status + " body=" + SseParse.clip(es, 2000))
            }
            return r
        }

        var errMsg: String? = null
        var lastChunk: JObj? = null
        val reader = LineReader(resp.bodyAsChannel())
        while (true) {
            val line = reader.readLine() ?: break
            currentCoroutineContext().ensureActive()
            if (session != null && session.aborted) break
            if (!line.startsWith("data:")) continue
            val payload = line.substring(5).trim()
            if (payload == "[DONE]") break
            if (payload.isEmpty()) continue
            try {
                val j = parseJson(payload) as? JObj ?: continue
                val errObj = j.optJSONObject("error")
                if (errObj != null) {
                    val em = errObj.optString("message", "")
                    if (errMsg == null && em.isNotEmpty()) errMsg = em
                    continue
                }
                lastChunk = j
                val choices = j.optJSONArray("choices")
                if (choices != null && choices.length() > 0) {
                    val ch = choices.optJSONObject(0)
                    if (ch != null) {
                        val delta = ch.optJSONObject("delta")
                        if (delta != null) {
                            val rp = SseParse.reasoningPiece(delta)
                            if (rp.isNotEmpty() && sink != null) sink.onReasoning(rp)
                            r.reasoning.append(rp)
                            val piece = SseParse.deltaPiece(delta)
                            if (piece.isNotEmpty()) {
                                if (r.firstTokMs < 0) r.firstTokMs = nowMs() - t0
                                r.pieces++
                                r.content.append(piece)
                                if (sink != null) sink.onDelta(piece)
                            }
                            SseParse.assembleToolCalls(delta.optJSONArray("tool_calls"), r.toolCalls)
                        }
                        val fr = ch.optString("finish_reason", "")
                        if (fr.isNotEmpty()) r.finishReason = fr
                    }
                }
                val u = j.optJSONObject("usage")
                if (u != null) {
                    r.tokens = u.optInt("completion_tokens", r.tokens)
                    val pt = u.optInt("prompt_tokens", -1)
                    if (pt >= 0) r.promptTokens = pt
                } else {
                    val tm = j.optJSONObject("timings")
                    if (tm != null) {
                        if (!call.plain) r.tokens = tm.optInt("predicted_n", r.tokens)
                        val pn = tm.optInt("prompt_n", -1)
                        if (pn >= 0) r.promptTokens = pn
                    }
                }
            } catch (_: Throwable) {
                // skip malformed chunk
            }
        }

        if (r.statsJson == null && call.plain && lastChunk != null) {
            val s = SseParse.statsFrom(lastChunk, nowMs() - t0, r.firstTokMs)
            if (s.isNotEmpty()) r.statsJson = s
        }
        val aborted = session != null && session.aborted
        if (errMsg != null && r.content.isEmpty() && r.toolCalls.isEmpty() && !aborted) {
            r.error = errMsg
            r.status = 400
            return r
        }
        if (r.finishReason == "tool_calls" && r.toolCalls.isEmpty()) {
            r.error = "模型声称要调工具但没有给出可解析的 tool_calls"
        }
        return r
    }

    private fun describe(e: Throwable): String =
        if (e.message != null) e::class.simpleName + ": " + e.message else (e::class.simpleName ?: "Throwable")

    /**
     * 逐字节行读取，语义对齐 java.io.BufferedReader.readLine：
     * \n、\r、\r\n 都是行尾；EOF 时返回最后一段（可能为空串），无内容则 null。
     */
    private class LineReader(private val ch: ByteReadChannel) {
        private val buf = ByteArray(8192)
        private var pos = 0
        private var len = 0
        private var line = ByteArray(256)
        private var lineLen = 0
        private var skipLf = false
        private var eof = false

        private suspend fun nextByte(): Int {
            if (pos >= len) {
                if (eof) return -1
                len = ch.readAvailable(buf, 0, buf.size)
                pos = 0
                if (len <= 0) {
                    eof = true
                    len = 0
                    return -1
                }
            }
            return buf[pos++].toInt() and 0xFF
        }

        suspend fun readLine(): String? {
            lineLen = 0
            var any = false
            while (true) {
                val b = nextByte()
                if (b < 0) {
                    if (!any && lineLen == 0) return null
                    return take()
                }
                any = true
                if (b == '\n'.code) {
                    if (skipLf) {
                        skipLf = false
                        continue
                    }
                    return take()
                }
                if (b == '\r'.code) {
                    skipLf = true
                    return take()
                }
                skipLf = false
                if (lineLen == line.size) line = line.copyOf(line.size * 2)
                line[lineLen++] = b.toByte()
            }
        }

        private fun take(): String {
            val s = line.decodeToString(0, lineLen)
            lineLen = 0
            return s
        }
    }
}
