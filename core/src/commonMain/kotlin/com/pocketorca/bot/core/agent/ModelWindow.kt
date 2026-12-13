package com.pocketorca.bot.core.agent

import com.pocketorca.bot.core.json.JObj
import com.pocketorca.bot.core.json.parseJson

/**
 * 上下文窗口解析（纯函数）。
 *
 * 口径（1213 用户定）：**不人为限制上下文**，以模型自己给出的窗口为准；
 * 拿不到具体值就不裁剪（返回 0 ⇒ AgentApi 不调 ContextBudget）。
 *
 * 优先级：llama.cpp `/props` 的运行中真实窗口 > `/models` 条目的窗口字段 > 已知模型表 > 0。
 * 注意顺序不可颠倒：`/props` 是「这台机器此刻真正开的 n_ctx」，比模型标称值更可信。
 */
object ModelWindow {

    /** 自动模式：跟随模型，拿不到就不裁剪。 */
    const val AUTO = 0

    /** 已知模型窗口表（小写子串匹配，长键在前避免 "gpt-4" 吃掉 "gpt-4o"）。 */
    private val KNOWN: List<Pair<String, Int>> = listOf(
        "gpt-4.1" to 1_047_576,
        "gpt-4o" to 128_000,
        "gpt-4-turbo" to 128_000,
        "gpt-4" to 128_000,
        "gpt-3.5" to 16_385,
        "deepseek" to 131_072,
        "claude" to 200_000,
        "gemini" to 1_048_576,
        "glm-4" to 131_072,
        "glm4" to 131_072,
        "qwen3" to 131_072,
        "qwen2.5" to 131_072,
        "qwen2" to 32_768,
        "kimi" to 131_072,
        "moonshot" to 131_072,
        "grok" to 131_072,
        "llama-3" to 131_072,
        "o3" to 200_000,
        "o4" to 200_000,
    )

    /** 按模型名查已知窗口；未知返回 0（= 不裁剪）。 */
    fun of(model: String?): Int {
        val m = model?.trim()?.lowercase().orEmpty()
        if (m.isEmpty()) return 0
        for ((k, v) in KNOWN) if (m.contains(k)) return v
        return 0
    }

    /** `/models` 响应里该模型自己的窗口字段（ApiBase 支持的多种命名）；没有返回 0。 */
    fun fromModelsBody(body: String?, model: String?): Int {
        if (body == null || model.isNullOrBlank()) return 0
        return try {
            val root = parseJson(body) as? JObj ?: return 0
            val arr = root.optJSONArray("data") ?: return 0
            for (i in 0 until arr.length()) {
                val it = arr.optJSONObject(i) ?: continue
                if (it.optString("id", "") == model) return ApiBase.ctxOf(it)
            }
            0
        } catch (_: Throwable) {
            0
        }
    }

    /** 合并三个来源，返回生效窗口；0 = 自动且未知（调用方不得裁剪）。 */
    fun resolve(model: String?, modelsCtx: Int, propsCtx: Int): Int {
        if (propsCtx > 0) return propsCtx
        if (modelsCtx > 0) return modelsCtx
        return of(model)
    }
}
