package com.pocketorca.bot.core.web

/**
 * 儿童安全最小措施（E-7）：成人/赌博/盗版站点黑名单。
 *
 * 只按 host 后缀匹配（不做 DNS），命中即从搜索结果剔除。`adlt=strict` 实测未见效果，
 * 不能依赖搜索引擎侧过滤；v0.1.x 复核（必要时改家长开关）。
 */
object WebSafety {

    /** 约 20 条硬编码域名；子域命中（host == d 或 endsWith(".$d")）。 */
    val BLOCKED_DOMAINS: List<String> = listOf(
        // 成人
        "pornhub.com", "xvideos.com", "xnxx.com", "xhamster.com", "redtube.com",
        "youporn.com", "onlyfans.com", "chaturbate.com", "javbus.com", "missav.com",
        // 赌博
        "bet365.com", "1xbet.com", "188bet.com", "betway.com", "pinnacle.com",
        // 盗版/资源站（高风险聚合）
        "thepiratebay.org", "1337x.to", "rarbg.to", "torrentz2.eu", "yts.mx",
    )

    fun isBlocked(url: String): Boolean {
        val host = UrlGuard.host(url) ?: return false
        return BLOCKED_DOMAINS.any { host == it || host.endsWith(".$it") }
    }
}
