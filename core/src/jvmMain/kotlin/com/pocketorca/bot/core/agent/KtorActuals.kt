package com.pocketorca.bot.core.agent

import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout

internal actual fun nowMs(): Long = System.currentTimeMillis()

/**
 * JVM/Android 共用的 HTTP 客户端装配（旧实现是裸 HttpURLConnection，无连接池概念）。
 * 超时统一走 HttpTimeout 插件；具体单次请求的读超时由 [LlmCall.readTimeoutMs] 覆盖式传入。
 */
fun newKtorClient(): HttpClient = HttpClient(OkHttp) {
    install(HttpTimeout) {
        connectTimeoutMillis = 5000
        requestTimeoutMillis = 960_000
        socketTimeoutMillis = 960_000
    }
    expectSuccess = false
}
