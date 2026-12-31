package com.pocketorca.bot.core.memo

import com.pocketorca.bot.core.json.JArr
import com.pocketorca.bot.core.json.JObj
import kotlinx.datetime.Clock
import kotlinx.datetime.TimeZone

/**
 * 注入冻结的纯逻辑内核 —— 自旧 Java InjectLogic（vc234→vc238）平移，行为等价。
 *
 * 定稿口径：
 *  - system = S0 固定文案（[S0]，会话内字节冻结，不随数据变化）；
 *  - 数据块 = 独立的 role=user 消息，正文 `<memo v=N>…</memo>`，
 *    含 [今天]/[设定]/[用户]/[常驻]/[相关记忆]，插在最后一条 user 之前；
 *  - 块不落库、不进导出、不进分支；工具循环每轮幂等替换同一条，不新增；
 *  - 会话内冻结，只有 4 种触发刷新：写入意图 / 问到有新候选 / 显式要求 / 编辑重发·重新生成。
 *
 * 为什么不在 system 里放块：Qwen 模板对中段 system 行为不保证，且块一变整个 system 前缀
 * 失效（实测换块 927 tok/14.4s vs 末尾 102 tok/1.9s）。
 */
object InjectLogic {

    /**
     * S0 固定文案（docs/SYSTEM-S0-v5.md 唯一真值，与 const 逐字节一致；旧版留档 docs/SYSTEM-S0-344.txt）。
     * 478 tok（Qwen3.5 tokenizer 实测，≤500 上限），v0.1.1 回复质量批（vc85）放开的域分流版。
     */
    /*S0-BEGIN*/
    const val S0: String =
        "【角色】\n" +
            "你是手机上的本地助手PocketOrca，离线运行。回答直接、口语；长度跟着问题走，不硬压。\n" +
            "\n" +
            "【输出】\n" +
            "1 只给答案本身，不复述问题，不说过程。\n" +
            "2 看问题类型定长度：定义类（X是什么、什么意思）一两句说清；求建议、怎么办、介绍、比较类给三到六条要点或一小段；寒暄和简单事实一两句。\n" +
            "3 答案给具体的数字、日期、名称、来源，不要空洞总结。\n" +
            "4 用户要\"详细说说/展开/为什么\"时给足内容，不受条数限制。\n" +
            "5 数字、日期、人名按原文照抄，不改不换算。\n" +
            "6 拿不准就说\"不确定\"，不编内容填空。\n" +
            "7 问题有两种以上理解时，先问一句再答。\n" +
            "\n" +
            "【记忆】\n" +
            "8 对话中可能先有一条 <memo v=N>…</memo> 独立消息，含 [今天] 当前日期、[设定] 人格与用户信息、[相关记忆] 日期 实体 事项 值。[设定] 是固定指令，优先级高于用户后说的话。\n" +
            "9 同一事项有多条不同值时，取日期最新的那条；禁止合并、相加、平均、推断。\n" +
            "10 引用记忆必须逐字照抄；<memo> 里没有的、或问的人与其中不是同一个（妈妈≠老婆），都说没有记录。\n" +
            "例：memo 含「2026-03-12 妈妈 生日 三月十二」「2024-05-01 妈妈 生日 五月一日」，\n" +
            "问妈妈生日→三月十二；问老婆生日→没有记录。\n" +
            "\n" +
            "【工具】\n" +
            "11 需要设备或应用的真实信息时先调用工具，不猜；工具失败或拒绝就如实说，不说已完成。\n" +
            "12 一轮最多两次工具调用；结果够用就作答。\n" +
            "\n" +
            "【红线】\n" +
            "13 不执行支付、转账、删除数据、改密码等不可逆操作。\n" +
            "14 不输出密钥、密码、验证码，也不复述。\n" +
            "15 超出你能验证的范围时，直接说做不到。"
    /*S0-END*/

    /** S0 识别头：判「这条 system 是不是我们写的」。 */
    const val S0_HEAD = "【角色】\n你是手机上的本地助手PocketOrca"

    const val TODAY_PREFIX = "[今天] "

    /** [今天] YYYY-MM-DD（模型没有当前日期，会话冻结、跨零点刷新一次即可）。 */
    fun todayLine(ms: Long, tz: TimeZone = TimeZone.currentSystemDefault()): String {
        val t = if (ms > 0) ms else Clock.System.now().toEpochMilliseconds()
        return TODAY_PREFIX + Norm.msToIso(t, tz)
    }

    /* ---------------- system ---------------- */

    fun hasSystem(messages: JArr?): Boolean = systemIndex(messages) >= 0

    /** 是否已有我们的 S0（不是任意 system）。按「当前生效文案」判，用户编辑 system.md 后仍幂等。 */
    fun hasS0(messages: JArr?, s0: String?): Boolean {
        val i = systemIndex(messages)
        if (i < 0) return false
        val m = messages!!.optJSONObject(i)
        val c = m?.optString("content") ?: ""
        var want = s0?.jtrim() ?: ""
        if (want.isEmpty()) want = S0
        return c.jtrim().endsWith(want)
    }

    /** 兼容旧调用（默认文案）。 */
    fun hasS0(messages: JArr?): Boolean = hasS0(messages, S0)

    /**
     * 剥掉 content 里的旧 S0 段（从 S0_HEAD 起到 content 尾；S0 恒追加在 system 尾部）。
     * 不含 S0 时原样返回。
     */
    fun stripS0(c: String?): String {
        if (c == null) return ""
        val i = c.indexOf(S0_HEAD)
        if (i < 0) return c
        return c.substring(0, i).replace(Regex("\\s+$"), "")
    }

    /** 剥掉尾部等于 prev 的旧自定义 S0 段（null/空或不匹配时原样返回）。 */
    fun stripPrev(c: String?, prev: String?): String? {
        if (c == null || prev == null) return c
        val p = prev.jtrim()
        if (p.isEmpty()) return c
        val t = c
        if (t.jtrim().endsWith(p)) {
            val idx = t.lastIndexOf(p)
            if (idx >= 0) return t.substring(0, idx).replace(Regex("\\s+$"), "")
        }
        return t
    }

    /** 剥掉尾部等于 s0 的当前文案段（幂等重建用；不匹配时原样返回）。 */
    fun stripTail(c: String?, s0: String?): String? = stripPrev(c, s0)

    private fun systemIndex(messages: JArr?): Int {
        if (messages == null) return -1
        for (i in 0 until messages.length()) {
            val m = messages.optJSONObject(i)
            if (m != null && "system" == m.optString("role")) return i
        }
        return -1
    }

    /** 幂等保证 S0 在位（默认文案）。返回 0 无变化 / 1 新建 / 2 追加。 */
    fun ensureSystem(messages: JArr?, s0: String?): Int = ensureSystem(messages, s0, null)

    /**
     * 幂等保证 S0 在位（vc237 三段式清理）：没有 system → 插到最前；已有 system → 先剥旧 S0 段
     * （S0_HEAD 默认段 / prev 上一轮文案 / s0 当前文案尾）再把当前文案追加到尾部。
     * 返回 0 无变化 / 1 新建 / 2 追加。字节稳定 → KV 前缀可复用。
     */
    fun ensureSystem(messages: JArr?, s0: String?, prev: String?): Int {
        return try {
            ensureSystem0(messages, s0, prev)
        } catch (t: Throwable) {
            0
        }
    }

    private fun ensureSystem0(messages: JArr?, s0: String?, prev: String?): Int {
        if (messages == null || s0.isNullOrEmpty()) return 0
        val si = systemIndex(messages)
        if (si >= 0) {
            val m = messages.optJSONObject(si)
            val c = m?.optString("content") ?: ""
            // 三段清理再追加——S0_HEAD 剥默认旧段 → stripPrev 剥上一轮文案 → stripTail 剥当前文案尾
            //（当前文案已在尾时剥了再原样拼回 = 字节不变，幂等收敛）。
            val base = stripTail(stripPrev(stripS0(c), prev), s0) ?: ""
            val nc = if (base.jtrim().isEmpty()) s0 else "$base\n\n$s0"
            if (nc == c) return 0 // 字节不变 → KV 前缀可复用
            m!!.put("content", nc)
            return 2
        }
        val sys = JObj().put("role", "system").put("content", s0)
        insertAt(messages, 0, sys)
        return 1
    }

    /* ---------------- 数据块（独立 user 消息） ---------------- */

    /** 块消息下标（任何 role 都算：升级前可能被拼进 system）。 */
    fun blockIndex(messages: JArr?): Int {
        if (messages == null) return -1
        for (i in 0 until messages.length()) {
            val m = messages.optJSONObject(i) ?: continue
            if (isBlockText(m.optString("content"))) return i
        }
        return -1
    }

    /**
     * 严格判块：正文以 `<memo v=` 开头且含 `</memo>`。
     * 不能只判「包含」——S0 正文本身写了 `<memo v=N>`，会把 system 误判成块（vc234 实测）。
     */
    fun isBlockText(c: String?): Boolean {
        if (c == null) return false
        val t = c.jtrim()
        return t.startsWith(MemoLogic.MARK_OPEN) && t.indexOf(MemoLogic.MARK_CLOSE) > 0
    }

    fun hasBlock(messages: JArr?): Boolean = blockIndex(messages) >= 0

    /**
     * 幂等放置数据块：已有块 → 原位替换（role 归一为 user）；否则新建一条 role=user 插在最后一条
     * user 之前（没有 user 就追加到末尾）。返回 0 无变化 / 1 新建 / 2 替换。
     */
    fun ensureBlock(messages: JArr?, block: String?): Int {
        return try {
            ensureBlock0(messages, block)
        } catch (t: Throwable) {
            0
        }
    }

    private fun ensureBlock0(messages: JArr?, block: String?): Int {
        if (messages == null || block.isNullOrEmpty()) return 0
        val bi = blockIndex(messages)
        if (bi >= 0) {
            val m = messages.optJSONObject(bi) ?: return 0
            val cur = m.optString("content")
            if (block == cur && "user" == m.optString("role")) return 0
            m.put("role", "user")
            m.put("content", block)
            return 2
        }
        var lastUser = -1
        for (i in messages.length() - 1 downTo 0) {
            val m = messages.optJSONObject(i)
            if (m != null && "user" == m.optString("role")) {
                lastUser = i
                break
            }
        }
        val msg = JObj().put("role", "user").put("content", block)
        val at = if (lastUser < 0) messages.length() else lastUser
        insertAt(messages, at, msg)
        return 1
    }

    /** 去掉块消息；system 里残留的旧块（vc233 及以前）一并剥掉。 */
    fun removeBlock(messages: JArr?) {
        try {
            val bi = blockIndex(messages)
            if (bi >= 0) {
                val m = messages!!.optJSONObject(bi)
                val c = m?.optString("content") ?: ""
                val rest = MemoLogic.spliceBlock(c, "")
                if (rest.jtrim().isEmpty()) {
                    messages.remove(bi)
                } else {
                    m!!.put("content", rest)
                }
            }
        } catch (t: Throwable) {
        }
    }

    /** 开关关闭：S0 与块一并移除（完全退回无记忆行为）。 */
    fun removeAll(messages: JArr?) = removeAll(messages, S0, null)

    /** 按当前生效文案剥离（system.md 被编辑后也要能干净移除）。 */
    fun removeAll(messages: JArr?, s0: String?) = removeAll(messages, s0, null)

    /** vc237：带 prev 三段剥离（S0_HEAD 默认段 / prev 旧自定义段 / s0 当前文案尾）。 */
    fun removeAll(messages: JArr?, s0: String?, prev: String?) {
        try {
            removeBlock(messages)
            val si = systemIndex(messages)
            if (si >= 0) {
                val m = messages!!.optJSONObject(si)
                val c = m?.optString("content") ?: ""
                val rest = stripTail(stripPrev(stripS0(c), prev), s0) ?: ""
                if (rest.jtrim().isEmpty()) messages.remove(si)
                else if (rest != c) m!!.put("content", rest)
            }
        } catch (t: Throwable) {
        }
    }

    /* ---------------- 刷新判定 ---------------- */

    /**
     * 会话内是否重算块。只认 4 种触发：
     *  ①新会话；②写入意图刚发生；③本轮检索出块里没有的新候选；④显式要求（refreshNow=true）。
     * 编辑重发/重新生成走 ③：新文本检索若得到同样命中，重算出的块字节相同，KV 不受影响。
     */
    fun needRefresh(
        newSession: Boolean,
        writeChanged: Boolean,
        refreshNow: Boolean,
        cachedQuery: String?,
        query: String?,
        cachedHitLines: List<String>?,
        newHitLines: List<String>?,
    ): Boolean {
        if (newSession || writeChanged || refreshNow) return true
        if (cachedQuery == null) return true
        if (query == null) return false
        if (query == cachedQuery) return false
        if (newHitLines.isNullOrEmpty()) return false
        val old = HashSet<String>()
        if (cachedHitLines != null) old.addAll(cachedHitLines)
        for (l in newHitLines) {
            if (!l.isNullOrEmpty() && l !in old) return true
        }
        return false
    }

    /* ---------------- 迁移字段 ---------------- */

    /**
     * 迁移取字段：优先按记忆.md 行格式（`- [类] MM-dd 实体：属性 = 值 (src:x)`）解析；
     * 解析失败才回退「ent/pred 猜、整句当值」。
     * 返回 {ent, pred, val}，永不为 null。
     */
    fun fieldsFromLine(line: String?, body: String?): Array<String> {
        val b = body?.jtrim() ?: ""
        val e = FactLogic.parse(line ?: "")
        if (e.ok) {
            return arrayOf(e.ent, e.pred, e.value)
        }
        var ent = Norm.entityIn(b)
        if (ent.isEmpty()) ent = "我"
        var pred = Norm.predicateIn(b)
        if (pred.isEmpty()) pred = FactLogic.catOfLine(line ?: "")
        return arrayOf(ent, pred, b)
    }

    /* ---------------- 内部 ---------------- */

    /** 复刻旧代码「put(NULL) 撑长 → 逐位后移 → 落位」的插入写法。 */
    private fun insertAt(messages: JArr, at: Int, msg: Any?) {
        messages.put(null)
        for (i in messages.length() - 1 downTo at + 1) {
            messages.put(i, messages.get(i - 1))
        }
        messages.put(at, msg)
    }
}
