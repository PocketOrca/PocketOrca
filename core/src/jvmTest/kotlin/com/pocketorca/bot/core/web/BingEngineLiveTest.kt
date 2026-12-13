package com.pocketorca.bot.core.web.engines

import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * 真网冒烟（默认跳过）：`POCKETORCA_LIVE=1 ./gradlew :core:jvmTest --tests '*BingEngineLiveTest'`
 * 只用于人工对拍/回归，不进 CI 门禁。
 */
class BingEngineLiveTest {

    @Test
    fun liveBingAndWiki() {
        if (System.getenv("POCKETORCA_LIVE") != "1") return
        val http = HttpClient(OkHttp) { expectSuccess = false }
        runBlocking {
            val hits = BingEngine(http).search("重庆 火锅 推荐", 10)
            assertTrue(hits.size >= 5, "live hits=${hits.size}")
            println("LIVE bing hits=${hits.size} first=${hits.first().title} url=${hits.first().url}")
            hits.take(3).forEach { println("  - ${it.title} | ${it.url} | ${it.snippet.take(40)}") }
            val wiki = WikiEngine(http).search("量子计算", 5)
            assertTrue(wiki.isNotEmpty())
            println("LIVE wiki hits=${wiki.size} first=${wiki.first().title}")

            val tool = com.pocketorca.bot.core.web.WebLookupTool(
                FallbackSearch(BingEngine(http), WikiEngine(http)),
                com.pocketorca.bot.core.web.KtorPageFetcher(http),
            )
            val r = tool.run("重庆 火锅 推荐")
            assertTrue(r.sources.isNotEmpty(), "tool sources empty")
            println("LIVE tool sources=${r.sources.size} failedFetches=${r.failedFetches} block=${r.answerBlock.length} chars")
            println("LIVE block head: " + r.answerBlock.take(160).replace("\n", " / "))

            // vc36 预算/门禁 A/B 摸底：正文条数、素材块字数、失败抓取数
            for (q in listOf("重庆 火锅 推荐", "海康威视 2026 财报", "宁德时代 麒麟电池", "iPhone 17 评测", "科技新闻")) {
                val t = System.currentTimeMillis()
                val res = runCatching { tool.run(q) }
                val ms = System.currentTimeMillis() - t
                res.getOrNull()?.let {
                    val bodies = it.sources.count { s -> !s.fromSnippet }
                    println(
                        "PROBE q=$q sources=${it.sources.size} bodies=$bodies failed=${it.failedFetches} " +
                            "block=${it.answerBlock.length} truncated=${it.truncated} ${ms}ms"
                    )
                } ?: println("PROBE q=$q error=${res.exceptionOrNull()?.let { e -> (e as? com.pocketorca.bot.core.web.WebLookupError)?.code ?: e.message }}")
                res.getOrNull()?.let { println("PROBE head q=$q: " + it.answerBlock.take(230).replace("\n", " / ")) }
            }
        }
    }
}
