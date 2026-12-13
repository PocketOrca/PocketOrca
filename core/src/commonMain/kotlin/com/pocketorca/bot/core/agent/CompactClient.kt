package com.pocketorca.bot.core.agent

import com.pocketorca.bot.core.json.JArr
import com.pocketorca.bot.core.json.JObj
import com.pocketorca.bot.core.json.parseJson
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
 * D 组：摘要生成的一次性非流式请求（旧 CompactClient.java 108 行，HTTP 换 Ktor）。
 *
 * 与 [KtorLlmPort] 的区别：不解析 SSE、不派发增量、读超时短（压缩必须快，
 * 失败立刻降级到「只裁工具历史」，绝不阻塞用户输入）。
 */
object CompactClient {

    const val CONNECT_MS = 5000
    const val READ_MS = 12000

    /** 结果：ok=false 时 error 必填（红线：失败必须报失败）。 */
    class Result {
        var ok: Boolean = false
        var summary: String = ""
        var error: String = ""
        var status: Int = 0
        var ms: Long = 0
    }

    suspend fun summarize(client: HttpClient, url: String, bearer: String?, msgs: JArr): Result {
        val r = Result()
        val t0 = nowMs()
        try {
            val body = CompactLogic.summaryBody(msgs, 600)
            val resp = client.post(url) {
                contentType(ContentType.Application.Json)
                if (!bearer.isNullOrEmpty()) header(HttpHeaders.Authorization, "Bearer " + bearer)
                setBody(body)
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
            val respText = resp.bodyAsText()
            val content = extractContent(respText)
            if (content == null || content.trim().isEmpty()) {
                r.error = "摘要为空（模型未返回正文）"
                return r
            }
            r.ok = true
            r.summary = content.trim()
            return r
        } catch (e: Throwable) {
            r.error = if (e.message != null) e::class.simpleName + ": " + e.message else (e::class.simpleName ?: "Throwable")
            return r
        } finally {
            r.ms = nowMs() - t0
        }
    }

    /** OpenAI 兼容非流式响应取 choices[0].message.content；解析失败返回 null。 */
    fun extractContent(resp: String?): String? {
        return try {
            if (resp == null) return null
            val j = parseJson(resp) as? JObj ?: return null
            val ch = j.optJSONArray("choices") ?: return null
            if (ch.length() == 0) return null
            val msg = ch.optJSONObject(0)?.optJSONObject("message") ?: return null
            val o = msg.opt("content")
            if (o is String) o else null
        } catch (_: Throwable) {
            null
        }
    }
}
