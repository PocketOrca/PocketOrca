package com.pocketorca.bot.core.agent

import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout

internal actual fun nowMs(): Long = System.currentTimeMillis()

/** Android 端 HTTP 客户端装配（与 jvmMain 同构；引擎 okhttp，android 目标不需要 CIO）。 */
fun newKtorClient(): HttpClient = HttpClient(OkHttp) {
    install(HttpTimeout) {
        connectTimeoutMillis = 5000
        requestTimeoutMillis = 960_000
        socketTimeoutMillis = 960_000
    }
    expectSuccess = false
}
