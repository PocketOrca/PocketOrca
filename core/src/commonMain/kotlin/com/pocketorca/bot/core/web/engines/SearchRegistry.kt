package com.pocketorca.bot.core.web.engines

import com.pocketorca.bot.core.web.SearchHit
import com.pocketorca.bot.core.web.WebErrors
import com.pocketorca.bot.core.web.WebLookupError
import com.pocketorca.bot.core.web.WebSearchPort

/**
 * 四层搜索注册表（任务书 §1，1214 两轮实测定稿）：
 * L1 Bing 直连 → L2 百度移动 UA → L3 DDG html → L4 自定义端点（配置了才参与）。
 *
 * failover 规则（W2 定案，与旧 FallbackSearch 的「UNAVAILABLE 不换源」不同——
 * 任务书 §1：按序免 key 先试，L4 兜底）：任一层失败（EMPTY / PARSE_FAILED /
 * BLOCKED / UNAVAILABLE / TIMEOUT / 空结果）→ 下一层；全败抛最后一个错误
 * （无任何错误记录时 SEARCH_UNAVAILABLE）。
 */
class SearchRegistry(
    private val layers: List<Layer>,
    /** 可注入时钟（熔断冷却判定用）；默认单调时钟，存量用法零改动。 */
    private val nowMs: () -> Long = DEFAULT_NOW,
) : WebSearchPort {

    /** 一层注册；engine 为 null = 未配置，直接跳过（如 L4 自定义端点没填）。 */
    data class Layer(val name: String, val engine: WebSearchPort?)

    /** 熔断器：连续 [FAIL_THRESHOLD] 次质量失败（空/无关/异常统一计数）→ 冷却期内跳过。 */
    private val health = EngineHealth()

    override suspend fun search(query: String, limit: Int): List<SearchHit> {
        var last: WebLookupError? = null
        for (l in layers) {
            val engine = l.engine ?: continue
            if (health.skip(l.name, nowMs())) continue
            try {
                val hits = engine.search(query, limit)
                if (hits.isEmpty()) {
                    last = WebLookupError(WebErrors.SEARCH_EMPTY, "「${l.name}」无结果")
                    health.fail(l.name, nowMs())
                    continue
                }
                // vc51：相关性硬校验——Bing/百度都会返回垃圾而不报错（1215 实测：字典页/
                // 反馈页/白酒广告），「有结果」不等于「相关」；垃圾不允许当选，走下一层。
                if (!relevant(query, hits)) {
                    last = WebLookupError(WebErrors.SEARCH_EMPTY, "「${l.name}」结果与查询无关")
                    health.fail(l.name, nowMs())
                    continue
                }
                health.success(l.name)
                return hits
            } catch (e: WebLookupError) {
                last = e
                health.fail(l.name, nowMs())
            } catch (t: Throwable) {
                last = WebLookupError(WebErrors.SEARCH_UNAVAILABLE, "「${l.name}」不可用：" + (t.message ?: t::class.simpleName))
                health.fail(l.name, nowMs())
            }
        }
        throw last ?: WebLookupError(WebErrors.SEARCH_UNAVAILABLE, "所有搜索源都不可用")
    }

    companion object {

        /** 默认时钟：进程启动起的单调毫秒（commonMain 无 System.currentTimeMillis）。 */
        private val DEFAULT_CLOCK = kotlin.time.TimeSource.Monotonic.markNow()
        private val DEFAULT_NOW = { DEFAULT_CLOCK.elapsedNow().inWholeMilliseconds }

        /** 熔断参数（vc53）：连续失败阈值 / 冷却时长。 */
        const val FAIL_THRESHOLD = 2
        const val COOLDOWN_MS = 600_000L

        /**
         * 相关性硬校验（纯函数，vc51）：查询里存在 ≥3 字的中文片段或 ≥2 字母的英文词，
         * 任一结果的 title/snippet/url 命中其一即算相关。
         *
         * 代价：品牌英文名与中文不一致的查询（如「海康威视 财报」命中 "Hikvision"）会被
         * 误判为不相关 → 走完 failover 如实报「查不到」。两害相权：宁可查不到，不给垃圾。
         */
        fun relevant(query: String, hits: List<SearchHit>): Boolean {
            // vc66（1220）：旧版只认「≥3 字连续片段」的 3-gram → 短词/短查询（2 字段）根本没词可查，
            // 直接 return true（「重庆 火锅 推荐」以前是空检查）；且单 gram 命中即放行（含「华为」
            // 的无关页也能过）。改成：全查询中文 2-gram + 至少命中 min(2, grams.size) 个。
            val cjkChars = query.filter { it in '\u4e00'..'\u9fff' }
            val cjkGrams = if (cjkChars.length >= 2) {
                cjkChars.windowed(2).map { it.toString() }.distinct()
            } else {
                emptyList()
            }
            val words = Regex("[A-Za-z]{2,}").findAll(query).map { it.value.lowercase() }.toList()
            if (cjkGrams.isEmpty() && words.isEmpty()) return true
            val needGrams = minOf(2, cjkGrams.size)
            for (h in hits) {
                val text = (h.title + " " + h.snippet + " " + h.url).lowercase()
                if (cjkGrams.isNotEmpty() && cjkGrams.count { text.contains(it) } >= needGrams) return true
                // 英文：单一 ≥4 字母词命中即算（真实资料页常只含实体名），否则须 ≥2 个 ≥2 字母词
                if (words.any { it.length >= 4 && text.contains(it) }) return true
                if (words.count { text.contains(it) } >= 2) return true
            }
            return false
        }
    }
}

/**
 * 引擎健康度熔断（vc53）：每层独立计连续质量失败次数（空结果 / 相关性不过 /
 * 抛错三类统一计数——「返回 200 但全是垃圾」与 HTTP 异常同等对待，vc50 的教训）。
 * 连续 [SearchRegistry.FAIL_THRESHOLD] 次失败 → 冷却 [SearchRegistry.COOLDOWN_MS]
 * 内跳过该层；冷却过期放行一次探测；任何一次成功即清零。纯类可离线单测。
 */
class EngineHealth {
    private val consecutive = HashMap<String, Int>()
    private val lastFailAt = HashMap<String, Long>()

    /** 是否应在本次调用跳过该层（冷却期内且失败计数未清）。 */
    fun skip(name: String, nowMs: Long): Boolean {
        val c = consecutive[name] ?: return false
        if (c < SearchRegistry.FAIL_THRESHOLD) return false
        return nowMs - (lastFailAt[name] ?: 0L) < SearchRegistry.COOLDOWN_MS
    }

    fun success(name: String) {
        consecutive.remove(name)
        lastFailAt.remove(name)
    }

    fun fail(name: String, nowMs: Long) {
        consecutive[name] = (consecutive[name] ?: 0) + 1
        lastFailAt[name] = nowMs
    }
}

