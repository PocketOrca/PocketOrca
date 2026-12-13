package com.pocketorca.bot.net

import com.pocketorca.bot.core.ApiUrl
import com.pocketorca.bot.core.AppLog
import com.pocketorca.bot.core.agent.ApiBase
import com.pocketorca.bot.core.agent.ModelWindow
import com.pocketorca.bot.core.ChatEvent
import com.pocketorca.bot.core.ChatMessage
import com.pocketorca.bot.core.ChatService
import com.pocketorca.bot.core.Settings
import com.pocketorca.bot.core.Role
import com.pocketorca.bot.core.Sse
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.timeout
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.preparePost
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsChannel
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import io.ktor.utils.io.readUTF8Line
import java.io.IOException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * OpenAI 兼容实现（对应 web 端 services/http.ts）：
 * listModels → GET {base}/models；stream → POST {base}/chat/completions SSE。
 */
class KtorChatService(
    private val client: HttpClient = defaultClient,
) : ChatService {

    override suspend fun listModels(baseUrl: String, apiKey: String): List<String> {
        val url = ApiUrl.models(baseUrl)
        if (url.isEmpty()) throw IOException("未配置 base_url")
        val res = client.get(url) {
            if (apiKey.isNotBlank()) header(HttpHeaders.Authorization, "Bearer $apiKey")
        }
        val body = res.bodyAsText()
        if (!res.status.isSuccess()) throw IOException("HTTP ${res.status.value} ${body.take(200)}")
        val ids = Sse.modelIds(body)
        if (ids.isEmpty()) throw IOException("响应里没有模型列表：${body.take(200)}")
        return ids
    }

    /**
     * 实际窗口解析：/props（llama.cpp 运行中 n_ctx）→ /models 条目 → 已知模型表 → 0（不裁剪）。
     * 结果按 base|model 进程内缓存：窗口只随服务端启动参数变，不必每轮都探。
     */
    override suspend fun modelWindow(baseUrl: String, apiKey: String, model: String): Int {
        val key = baseUrl.trim() + "|" + model
        windowCache[key]?.let { return it }

        var props = 0
        // llama.cpp 的 /props 挂在根路径（非 /v1），仅本地/自建端点会命中
        val root = baseUrl.trim().trimEnd('/').removeSuffix("/v1")
        if (root.isNotEmpty()) {
            try {
                val r = client.get("$root/props") { timeout { requestTimeoutMillis = 4_000 } }
                if (r.status.isSuccess()) props = ApiBase.propsCtx(r.bodyAsText())
            } catch (_: Throwable) {
            }
        }

        var perModel = 0
        try {
            val url = ApiUrl.models(baseUrl)
            if (url.isNotEmpty()) {
                val r = client.get(url) {
                    timeout { requestTimeoutMillis = 6_000 }
                    if (apiKey.isNotBlank()) header(HttpHeaders.Authorization, "Bearer $apiKey")
                }
                if (r.status.isSuccess()) perModel = ModelWindow.fromModelsBody(r.bodyAsText(), model)
            }
        } catch (_: Throwable) {
        }

        val v = ModelWindow.resolve(model, perModel, props)
        AppLog.mark("ctx: model=$model props=$props models=$perModel -> ${if (v > 0) v else "自动(不裁剪)"}")
        if (v > 0) windowCache[key] = v
        return v
    }

    override fun stream(history: List<ChatMessage>, settings: Settings, sessionId: String?): Flow<ChatEvent> = flow {
        val url = ApiUrl.chatCompletions(settings.baseUrl)
        if (url.isEmpty()) throw IOException("未配置 base_url")
        AppLog.mark("http: POST $url model=${settings.model}")

        val payload = buildJsonObject {
            put("model", settings.model)
            put("stream", true)
            put("messages", buildJsonArray {
                history.forEach { msg ->
                    add(buildJsonObject {
                        put("role", if (msg.role == Role.USER) "user" else "assistant")
                        put("content", msg.text)
                    })
                }
            })
        }.toString()

        client.preparePost(url) {
            contentType(ContentType.Application.Json)
            if (settings.apiKey.isNotBlank()) {
                header(HttpHeaders.Authorization, "Bearer ${settings.apiKey}")
            }
            setBody(payload)
        }.execute { response ->
            AppLog.mark("http: status ${response.status.value}")
            if (!response.status.isSuccess()) {
                val body = runCatching { response.bodyAsText() }.getOrDefault("")
                throw IOException("HTTP ${response.status.value}: ${body.take(300)}")
            }
            val channel = response.bodyAsChannel()
            AppLog.mark("http: stream open")
            var firstLineLogged = false
            while (!channel.isClosedForRead) {
                val line = channel.readUTF8Line() ?: break
                if (!firstLineLogged) {
                    firstLineLogged = true
                    AppLog.mark("http: first raw line len=${line.length}")
                }
                val data = Sse.dataOf(line) ?: continue
                if (data == Sse.DONE) break
                Sse.contentOf(data)?.let { emit(ChatEvent.Delta(it)) }
            }
            AppLog.mark("http: stream closed")
        }
    }

    companion object {
        /** base|model → 解析出的窗口（进程内，只缓存确定值）。 */
        private val windowCache = java.util.concurrent.ConcurrentHashMap<String, Int>()

        private val defaultClient: HttpClient by lazy {
            HttpClient(OkHttp) {
                expectSuccess = false
                install(HttpTimeout) {
                    requestTimeoutMillis = 300_000
                    connectTimeoutMillis = 15_000
                    socketTimeoutMillis = 300_000
                }
            }
        }
    }
}
