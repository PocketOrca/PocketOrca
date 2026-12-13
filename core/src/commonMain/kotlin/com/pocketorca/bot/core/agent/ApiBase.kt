package com.pocketorca.bot.core.agent

import com.pocketorca.bot.core.json.JArr
import com.pocketorca.bot.core.json.JObj
import com.pocketorca.bot.core.json.parseJson

/**
 * D 组：模型 API 端点规范化（旧 ApiBase.java 120 行，纯函数）。
 *
 * 规则：去尾部斜杠 → 空串原样返回（=本地 llama-server）→ 无 /vN 后缀补 /v1。
 * /models 解析成 [{id, ctx}]；ctx 依次读上下文窗口字段，llama.cpp 的嵌套 meta.n_ctx 兜底。
 */
object ApiBase {

    /** 模型列表上限：巨表（OpenRouter 300+）也只取前 200。 */
    const val MAX_MODELS = 200

    private val V_SUFFIX = Regex("/v\\d+$")

    fun norm(base: String?): String {
        var b = (base ?: "").trim()
        while (b.endsWith("/")) b = b.substring(0, b.length - 1)
        if (b.isEmpty()) return ""
        if (!V_SUFFIX.containsMatchIn(b)) b += "/v1"
        return b
    }

    /**
     * 取单条模型条目的上下文窗口：顶层（context_length/context_window/max_model_len/
     * max_context_length/n_ctx）→ llama.cpp 嵌套 meta.n_ctx。n_ctx_train 不算。
     */
    fun ctxOf(it: JObj?): Int {
        if (it == null) return 0
        var c = it.optInt("context_length", 0)
        if (c <= 0) c = it.optInt("context_window", 0)
        if (c <= 0) c = it.optInt("max_model_len", 0)
        if (c <= 0) c = it.optInt("max_context_length", 0)
        if (c <= 0) c = it.optInt("n_ctx", 0)
        if (c <= 0) {
            val meta = it.optJSONObject("meta")
            if (meta != null) {
                c = meta.optInt("n_ctx", 0)
                if (c <= 0) c = meta.optInt("context_length", 0)
            }
        }
        return if (c > 0) c else 0
    }

    /** 解析 OpenAI 兼容 /v1/models → [{id, ctx}]。任何异常/非对象返回 "[]"，绝不抛。 */
    fun modelsJson(body: String?): String {
        val ms = JArr()
        try {
            if (body == null) return ms.toString()
            val b = body.trim()
            if (!b.startsWith("{")) return ms.toString()
            val bo = parseJson(b) as? JObj ?: return ms.toString()
            val da = bo.optJSONArray("data")
            var i = 0
            while (da != null && i < da.length() && ms.length() < MAX_MODELS) {
                val it = da.optJSONObject(i)
                i++
                if (it == null) continue
                val id = it.optString("id", "")
                if (id.isEmpty() || id == "null") continue
                val c = ctxOf(it)
                val e = JObj()
                e.put("id", id)
                if (c > 0) e.put("ctx", c)
                ms.put(e)
            }
        } catch (_: Throwable) {
        }
        return ms.toString()
    }

    /** llama.cpp GET /props → 运行中真实窗口（default_generation_settings.n_ctx）。失败返回 0。 */
    fun propsCtx(body: String?): Int {
        try {
            if (body == null) return 0
            val b = body.trim()
            if (!b.startsWith("{")) return 0
            val bo = parseJson(b) as? JObj ?: return 0
            val dg = bo.optJSONObject("default_generation_settings")
            var c = if (dg != null) dg.optInt("n_ctx", 0) else 0
            if (c <= 0) c = bo.optInt("n_ctx", 0)
            return if (c > 0) c else 0
        } catch (_: Throwable) {
            return 0
        }
    }

    /** 把 ctx 补进 modelsJson 产物里缺窗口的条目（已带 ctx 的不覆盖）；ctx<=0 原样返回。 */
    fun withCtx(modelsJson: String?, ctx: Int): String {
        try {
            val b = if (modelsJson == null || modelsJson.trim().isEmpty()) "[]" else modelsJson
            val a = parseJson(b) as? JArr ?: return "[]"
            val c = if (ctx > 0) ctx else 0
            if (c <= 0) return a.toString()
            for (i in 0 until a.length()) {
                val o = a.optJSONObject(i) ?: continue
                try {
                    if (o.optInt("ctx", 0) <= 0) o.put("ctx", c)
                } catch (_: Throwable) {
                }
            }
            return a.toString()
        } catch (_: Throwable) {
            return "[]"
        }
    }

    /** /models 的 base（…/v1）→ llama.cpp 的 /props 地址（同主机根路径）。 */
    fun propsUrl(base: String?): String {
        var b = (base ?: "").trim()
        while (b.endsWith("/")) b = b.substring(0, b.length - 1)
        if (b.isEmpty()) return ""
        if (b.endsWith("/v1")) b = b.substring(0, b.length - 3)
        return b + "/props"
    }
}
