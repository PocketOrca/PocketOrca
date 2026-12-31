package com.pocketorca.bot.core.memo

/**
 * vc71 注入相关性门控（记忆串扰修复，1222）。
 *
 * 病灶（真机实据）：事实层三段 [常驻]/[备忘]/[经历] 无条件进上下文（"不依赖查询"是原设计），
 * 存量抽取产物（如 vc60 测试残留「老婆生日是5月8日」）每轮都被 4B 看见，无关提问时被"热心"
 * 提及 → 答案串扰。prompt 禁令无效（vc67 同族病），必须代码硬拦。
 *
 * 修法：复用 RecentChat.pickByQuery 同一套确定性词元（Recall.parse 实词、剥停用词、≥2 字、
 * 剔泛词），对三段逐行过滤——与查询实词有交集才注入，交集为空整段不进（宁缺勿噪）。
 * [设定]/[用户]/[今天]/命中行不受影响：前者是确定性人设容器，后者本来就按查询检索。
 *
 * query = null 时原样放行（golden/旧路径字节等价）。
 */
object InjectGate {

    /** 泛词：太常见，命中它们等于没有门控（vc60 从 RecentChat 上收为单一事实源）。 */
    val GENERIC_TERMS = setOf(
        "历史", "新闻", "天气", "消息", "资料", "内容", "事情", "东西", "情况", "问题", "信息",
    )

    /** 查询实词：Recall.parse 拆词 → ≥2 字 → 剔泛词（含复合词：「讲讲历史」含「历史」也剔）。 */
    fun terms(query: String?, nowMs: Long): List<String> {
        val q = Norm.text(query ?: "").jtrim()
        if (q.isEmpty()) return emptyList()
        val ts = Recall.parse(q, nowMs).terms.toMutableList()
        // vc81：单字谓词键放行。「我的车是什么？」的「车」被两道 ≥2 字规则滤掉（Recall 切词
        // t.length<2 丢弃 + 本函数 length>=2 过滤）→ 实词为空 → 三段整段不注入，答错/答不出
        // （1对3错实锤）。修法：PRED 字典里的单字键（当前仅「车」）若原句含它则补进词元，
        // 再走统一泛词过滤。不放大 ENT/任意单字（「我」会全量放行，门控等于没有）。
        for (i in 0 until Norm.predCount) {
            val k = Norm.predKey(i)
            if (k.length == 1 && q.contains(k) && !ts.contains(k)) ts.add(k)
        }
        return ts.filter { GENERIC_TERMS.none { g -> it.contains(g) } }
    }

    /**
     * 门控一行列表：无实词或零命中 → 空（调用方按 isNullOrEmpty 跳段）。
     * query 为 null → 原样返回（旧行为）。
     */
    fun filterLines(lines: List<String>?, query: String?, nowMs: Long): List<String>? {
        if (lines == null) return null
        if (query == null) return lines
        val ts = terms(query, nowMs)
        if (ts.isEmpty()) return emptyList()
        return lines.filter { l -> ts.any { l.contains(it, ignoreCase = true) } }
    }
}
