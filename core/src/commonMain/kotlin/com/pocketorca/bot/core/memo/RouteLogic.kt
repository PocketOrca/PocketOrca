package com.pocketorca.bot.core.memo

/**
 * BC-2e：`memo/RouteLogic.java`（90 行）的 Kotlin 平移。纯函数、零平台依赖。
 *
 * vc240 的抽取行入库路由：抽出行先与 facts 里同 (ent,pred) 的 active 行对账，四分支矩阵——
 *  ① 无命中且 conf>=AUTO_CONF → INSERT（直写 facts，src=llm，trust=0.65）
 *  ② 有命中且值相同（Norm.text 归一后）→ TOUCH（只刷 updated，不入库）
 *  ③ 有命中且值不同且 conf>=AUTO_CONF → REPLACE（旧值 superseded，新值 trust=0.65）
 *  ④ conf<AUTO_CONF（或解析存疑）→ PROPOSAL（待用户裁决）
 *
 * low-conf 值不同不自动覆盖——宁可多问一句，不许静默改写用户记忆。
 */
object RouteLogic {

    /** 直写阈值（边界：conf=0.7 恰在界上 → 直写）。golden 对拍等价用，勿改。 */
    const val AUTO_CONF = 0.7

    /** vc68：线上抽取直写阈值（FactExtractor 经 routeSimilar 用）。模型自报 conf 偏宽松，收紧到 0.85，
     *  0.7-0.85 段的行降级进 proposals 走记忆页人工采纳。 */
    const val LIVE_AUTO_CONF = 0.85

    const val INSERT = "insert"
    const val TOUCH = "touch"
    const val REPLACE = "replace"
    const val PROPOSAL = "proposal"

    /** 直写 facts 的信任度（低于手动 1.0，高于提案未采纳）。 */
    const val TRUST_LLM = 0.65

    /** 提案被用户采纳后的信任度（vc240 §2.3）。 */
    const val TRUST_ACCEPTED = 0.85

    /** 一条路由结果。hit 仅在 TOUCH/REPLACE 时非空。 */
    class Action(act: String?, val row: ExtractLogic.Row?, val hit: FactLogic.Row?) {
        val act: String = act ?: PROPOSAL

        /** P0-3(1214)：批内仲裁降级——同 (ent,pred) 后到者胜，败者降为提案，不静默丢。 */
        fun asProposal(): Action = Action(PROPOSAL, row, hit)
    }

    /** 判定用值归一：Norm.text（全半角/尾标点）+ 大小写折叠（仅判定，不改存储值）。 */
    internal fun cmpVal(v: String?): String = Norm.text(v).lowercase()

    /** 单行判定（纯函数）。rows 已过 ExtractLogic.clean（ent/pred/val 已归一）。
     *  threshold 默认=旧 Java 对拍值；线上抽取直写（routeSimilar）传 LIVE_AUTO_CONF。 */
    fun actFor(row: ExtractLogic.Row?, hit: FactLogic.Row?, threshold: Double = AUTO_CONF): String {
        if (row == null) return PROPOSAL
        if (hit == null) return if (row.conf >= threshold) INSERT else PROPOSAL
        if (cmpVal(hit.value) == cmpVal(row.value)) return TOUCH
        return if (row.conf >= threshold) REPLACE else PROPOSAL
    }

    /** 批量路由：rows=抽取行，actives=facts 当前 active 行（调用方过滤 superseded/pending/deleted）。 */
    fun route(rows: List<ExtractLogic.Row?>?, actives: List<FactLogic.Row?>?): List<Action> {
        val out = ArrayList<Action>()
        if (rows == null) return out
        for (r in rows) {
            if (r == null) continue
            val hit = findHit(r, actives)
            out.add(Action(actFor(r, hit), r, hit))
        }
        return out
    }

    /** 同 (ent,pred) 精确匹配（两侧都已 Norm 归一；防 null）。与旧 Java 行为等价（golden 对拍）。 */
    fun findHit(row: ExtractLogic.Row?, actives: List<FactLogic.Row?>?): FactLogic.Row? {
        if (row == null || actives == null) return null
        val ent = row.ent
        val pred = row.pred
        for (r in actives) {
            if (r == null) continue
            if (ent == r.ent && pred == r.pred) return r
        }
        return null
    }

    /**
     * vc60 近义键匹配：精确无命中时，若两侧 ent/pred 均非空且一方包含另一方，视为同一事项。
     * 让冲突能走 REPLACE（旧值 superseded）。真机实据：先抽 (我,配偶生日,3月5日) 再抽
     * (我老婆,生日,4月6日)，键不同 → 两条都 live，旧值永不 supersede。
     * 只在 [routeSimilar] 用（[route]/[findHit] 保持旧 Java 对拍等价，不参与 golden）。
     */
    /** 泛化 pred 桶：抽取模型漏 pred 时 ExtractLogic.clean 用 cat 兜底（「事实」），
     *  vc61 真机实据 (我,事实,老婆生日是5月8日) 键永远匹配不上 (我,配偶生日)/(我老婆,生日)。 */
    private val GENERIC_PREDS = setOf("事实", "信息", "内容", "资料", "其他", "其它")

    /**
     * vc61：泛化 pred 行从 value 里反推谓词（「老婆生日是5月8日」→ 「生日」）。
     * 仅在 pred 空或落进泛化桶时改写；有具体 pred 的行原样返回（不动既有行为）。
     */
    fun refineRow(row: ExtractLogic.Row): ExtractLogic.Row {
        if (row.pred.isNotEmpty() && row.pred !in GENERIC_PREDS) return row
        val alt = Norm.predicateIn(row.value)
        if (alt.isEmpty() || alt in GENERIC_PREDS) return row
        return ExtractLogic.Row(row.ent, alt, row.value, row.cat, row.conf)
    }

    /** vc61：近义键命中的是「这一个事项」——同事项可能已有多条双轨行（(我,配偶生日) 与 (我老婆,生日)），
     *  全部列出以便新值把它们一起 supersede。 */
    fun findSimilarAll(row: ExtractLogic.Row?, actives: List<FactLogic.Row?>?): List<FactLogic.Row> {
        val out = ArrayList<FactLogic.Row>()
        if (row == null || actives == null) return out
        val refined = refineRow(row)
        val ent = refined.ent
        val preds = listOfNotNull(refined.pred.takeIf { it.isNotEmpty() }, row.pred.takeIf { it.isNotEmpty() }).distinct()
        if (ent.isEmpty() || preds.isEmpty()) return out
        for (r in actives) {
            if (r == null) continue
            val e = r.ent
            val p = r.pred
            if (e.isEmpty() || p.isEmpty()) continue
            val entOk = e == ent || e.startsWith(ent) || ent.startsWith(e)
            val predOk = preds.any { it == p || p.contains(it) || it.contains(p) }
            if (entOk && predOk) out.add(r)
        }
        return out
    }

    fun findSimilar(row: ExtractLogic.Row?, actives: List<FactLogic.Row?>?): FactLogic.Row? {
        findHit(row, actives)?.let { return it }
        return findSimilarAll(row, actives).firstOrNull()
    }

    /** vc60：抽取入库用 — 精确 + 近义键兜底（FactExtractor 用这个，不再用 route()）。 */
    fun routeSimilar(rows: List<ExtractLogic.Row?>?, actives: List<FactLogic.Row?>?): List<Action> {
        val out = ArrayList<Action>()
        if (rows == null) return out
        for (r in rows) {
            if (r == null) continue
            val hit = findSimilar(r, actives)
            out.add(Action(actFor(r, hit, LIVE_AUTO_CONF), r, hit))
        }
        return out
    }
}
