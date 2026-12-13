package com.pocketorca.bot.core.web

// URL 安全校验（SSRF）：searxng 返回的 URL 不可信，抓取前必须过这一关。
// commonMain 无 java.net，用最小解析器；只校验 host 字面量，不做 DNS 解析（本机不做 DNS 前置校验，靠解析后拒绝环回字面量 + 端口白名单）。

object UrlGuard {

    private val URL = Regex("^(https?)://([^/?#]+)(.*)$", RegexOption.IGNORE_CASE)
    private val IPV4 = Regex("^(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})$")

    /** 取 host（去 userinfo、去端口、小写）。非法返回 null。 */
    fun host(raw: String): String? {
        if (raw.isEmpty() || raw.length > WebLimit.MAX_URL_CHARS) return null
        if (raw.any { it == '\r' || it == '\n' || it == '\u0000' }) return null
        val m = URL.find(raw.trim()) ?: return null
        val authority = m.groupValues[2].substringAfter('@')
        val h = if (authority.startsWith("[")) authority.substringBefore(']') + "]" else authority.substringBefore(':')
        return h.lowercase().takeIf { it.isNotEmpty() }
    }

    fun isAllowed(raw: String): Boolean {
        val h = host(raw) ?: return false
        if (h == "localhost" || h.endsWith(".local") || h.endsWith(".internal")) return false
        if (h == "::1" || h == "[::1]" || h == "0.0.0.0") return false
        IPV4.find(h)?.let { m ->
            val a = m.groupValues[1].toIntOrNull() ?: return false
            val b = m.groupValues[2].toIntOrNull() ?: return false
            return !(a == 127 || a == 10 || a == 0 || a == 169 && b == 254 ||
                a == 172 && b in 16..31 || a == 192 && b == 168 || a >= 224)
        }
        return true
    }

    /** 去掉查询串里的敏感参数（日志/摘要用）。 */
    fun redact(raw: String): String = raw.substringBefore('?').take(200)
}
