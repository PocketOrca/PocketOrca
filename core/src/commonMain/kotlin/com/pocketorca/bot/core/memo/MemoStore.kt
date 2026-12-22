package com.pocketorca.bot.core.memo

import com.pocketorca.bot.core.db.Db
import com.pocketorca.bot.core.json.JArr
import com.pocketorca.bot.core.json.JObj
import com.pocketorca.bot.core.port.FlagStore
import com.pocketorca.bot.core.port.MemoFiles
import com.pocketorca.bot.core.port.MemoNames
import com.pocketorca.bot.core.port.ReadStatus
import kotlinx.datetime.Clock
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.toLocalDateTime

/**
 * 记忆便签文件层（旧 `memo/MemoStore.java` 988 行，vc227→vc242）—— 全量平移（A 方案）。
 *
 * 文件：`memo/{设定,system,记忆,today,archival,proposals,deleted}.md`
 * - 写：tmp + fsync + rename（原子）；写前把旧文件复制成 .bak；
 * - 读：主文件读异常 → 用 .bak 恢复并记 lastError；文件不存在 → 空串（**不**走 .bak，旧语义如此）；
 * - system.md = S0 运行时覆盖，空则回落 InjectLogic.S0；
 * - 版本号：只跟稳定区 设定.md 内容 hash 走，变化才 +1（保 KV 前缀缓存）；
 * - 删除：软删进 deleted.md（7 天可撤销），过期由 purgeDeleted 清掉。
 *
 * 偏差（已记账）：
 *  - `Log.i/Log.w` 观测点不搬（无日志端口）；
 *  - `sha256` 用 `Sha256`（common 实现，JDK 对拍），旧实现的 "hashCode 兜底" 分支不可达故不保留；
 *  - 旧 `System.currentTimeMillis()` 全部走注入时钟（生产等价）。
 */
class MemoStore(
    private val files: MemoFiles?,
    private val prefs: FlagStore?,
    private val db: Db,
    private val now: () -> Long = { Clock.System.now().toEpochMilliseconds() },
) : FactStore.MemoSink {

    private var lastError: String = ""
    private var factsInst: FactStore? = null
    private var migrated: Boolean = false

    /** 命中反馈防抖键（同会话同问法只计 1 次）。 */
    private var lastMarkKey: String = ""

    private var sessionEpoch: Int = 1
    private var writeStamp: Long = 0L
    private var lastInjectTok: Int = 0
    private var lastInjectVer: Int = 0
    private var lastInjectAt: Long = 0L
    private var lastInjectText: String = ""

    init {
        ensureDefaults()
        // 一次性把 soul+user 合成 设定.md、memory.md 条目迁进 facts（幂等）
        try {
            migrateFactsV5()
        } catch (t: Throwable) {
        }
        // 启动时自动衰减归档一次（判据幂等）
        try {
            lifecycleDecay()
        } catch (t: Throwable) {
        }
    }

    /** 事实层（facts 表）。 */
    fun facts(): FactStore {
        var f = factsInst
        if (f == null) {
            f = FactStore(db, this, now)
            // P1-3(1214)：事实层任何成功写入 → 刷 writeStamp，下轮注入块立即重算
            f!!.onWritten = { writeStamp = now() }
            factsInst = f
        }
        return f!!
    }

    /** 事实层开关（memo.facts）：关掉后注入/写入退回 md 便签路径。 */
    fun factsOn(): Boolean = flag("memoFacts")

    fun available(): Boolean = files != null

    fun lastError(): String = lastError

    fun setLastError(msg: String?) {
        lastError = msg ?: ""
    }

    /* ---------------- 开关 ---------------- */

    fun injectOn(): Boolean = flag("memoInject")

    fun writeOn(): Boolean = flag("memoWrite")

    /** LLM 抽取开关（默认关）。 */
    fun extractOn(): Boolean {
        val p = prefs ?: return false
        return try {
            p.getBool("memoExtract", false)
        } catch (t: Throwable) {
            false
        }
    }

    /** M5：便签过期过滤开关（默认 on；测试可翻转校验注入恢复）。 */
    fun expireFilterOn(): Boolean = flag("memoExpireFilter")

    private fun flag(key: String): Boolean {
        val p = prefs ?: return true
        return try {
            p.getBool(key, true)
        } catch (t: Throwable) {
            true
        }
    }

    /** 记忆页开关写回（inject/write/extract/facts）。prefs 缺失时静默。 */
    fun setSwitch(key: String, on: Boolean) {
        try {
            prefs?.putBool(key, on)
        } catch (t: Throwable) {
            lastError = "开关写入失败：" + (t.message ?: t::class.simpleName ?: "Throwable")
        }
    }

    /* ---------------- 文件读写 ---------------- */

    private fun fileName(name: String): String = "$name.md"

    fun ensureDefaults() {
        if (files == null) return
        val names = arrayOf(
            MemoNames.SETTING, MemoNames.SYSTEM, MemoNames.MEMORY, MemoNames.TODAY,
            MemoNames.ARCHIVAL, MemoNames.PROPOSALS, MemoNames.DELETED,
        )
        for (name in names) {
            if (!files.exists(fileName(name))) {
                try {
                    writeAtomic(name, if (MemoNames.SYSTEM == name) InjectLogic.S0 else "")
                } catch (t: Throwable) {
                    // 首次建文件失败不致命
                }
            }
        }
    }

    /** 当前生效的 S0 文案：system.md 为空/读不到 → 回落 InjectLogic.S0。 */
    fun s0Text(): String {
        val s = if (files == null) "" else read(MemoNames.SYSTEM).jtrim()
        return if (s.isEmpty()) InjectLogic.S0 else s
    }

    /** 读文件；主文件读异常时用 .bak 兜底。失败返回 "" 并记 lastError（不静默）。 */
    fun read(name: String): String {
        if (files == null) return ""
        val out = files.read(fileName(name))
        if (out.status != ReadStatus.OK) {
            if (out.status == ReadStatus.MISSING) return "" // 旧 readRaw：不存在 → ""
            val bak = files.read(fileName(name) + ".bak")
            if (bak.status == ReadStatus.OK) {
                lastError = "$name.md 读取失败，已使用 .bak"
                try {
                    writeAtomic(name, bak.text)
                } catch (t: Throwable) {
                }
                return bak.text
            }
            lastError = "$name.md 读取失败"
            return ""
        }
        return out.text
    }

    /** 原子写：旧文件先备份 .bak，再写 .tmp + fsync + rename。失败返回 false 并记 lastError。 */
    override fun writeAtomic(name: String, content: String): Boolean {
        val fs = files ?: run {
            lastError = "存储不可用"
            return false
        }
        return try {
            val target = fileName(name)
            if (fs.exists(target)) {
                val old = fs.read(target)
                if (old.status == ReadStatus.OK) fs.write(target + ".bak", old.bytes, sync = false)
            }
            val tmp = fileName(name) + ".tmp"
            fs.write(tmp, content.encodeToByteArray(), sync = true)
            if (fs.exists(target) && !fs.delete(target)) {
                lastError = "$name.md 旧文件无法替换"
                return false
            }
            if (!fs.rename(tmp, target)) {
                lastError = "$name.md rename 失败"
                return false
            }
            true
        } catch (t: Throwable) {
            lastError = "$name 写入失败: " + msg(t)
            false
        }
    }

    /* ---------------- 版本号（只跟稳定区） ---------------- */

    /** 稳定区内容不变 → 返回旧版本号；变了 → +1 并持久化。 */
    fun versionFor(stableContent: String?): Int {
        val hash = Sha256.hex(stableContent ?: "")
        var ver = 1
        val exists = files != null && files.exists(MemoNames.VERSION_FILE)
        if (exists) {
            val raw = files!!.read(MemoNames.VERSION_FILE)
            if (raw.status == ReadStatus.OK) {
                val parts = raw.text.jtrim().split("|")
                ver = parts[0].jtrim().toIntOrNull() ?: 1
                if (ver < 1) ver = 1
                if (parts.size > 1 && parts[1].jtrim() == hash) return ver
            }
        }
        ver = maxOf(1, ver + if (exists) 1 else 0)
        val line = "$ver|$hash\n"
        try {
            files!!.write(MemoNames.VERSION_FILE, line.encodeToByteArray(), sync = true)
        } catch (t: Throwable) {
            lastError = "版本号写入失败: " + msg(t)
        }
        return ver
    }


    /* ---------------- 组装注入 ---------------- */

    /** 按查询组装注入块（开关关闭返回 null）。
     *  vc71 relevanceGate=true 时对 [常驻]/[备忘]/[经历] 做查询实词门控（默认 false=旧行为，golden 字节等价）。 */
    fun buildFor(query: String?, relevanceGate: Boolean = false): MemoLogic.Block? {
        if (!injectOn() || files == null) return null
        val setting = read(MemoNames.SETTING).jtrim()
        val valHits = hitLinesFor(query)
        var hits: List<String>? = valHits
        val nowMs = now()
        var resident = residentLines(hits)
        var notes = noteLines()
        var episodes = episodeLines()
        if (relevanceGate && query != null) {
            // 命中行也过同一道门：泛/宽词（如「日期」）会撞出无关行（1222 实据：老婆生日被《沙丘3》问题拽进 [相关记忆]）
            hits = InjectGate.filterLines(hits, query, nowMs) ?: emptyList()
            resident = InjectGate.filterLines(resident, query, nowMs) ?: emptyList()
            notes = InjectGate.filterLines(notes, query, nowMs) ?: emptyList()
            episodes = InjectGate.filterLines(episodes, query, nowMs) ?: emptyList()
        }
        val ver = versionFor(setting)
        val b = MemoLogic.build(setting, null, resident, hits, ver, InjectLogic.todayLine(nowMs), notes, episodes)
        if (b != null && b.skipped) {
            lastError = "设定.md 超过 " + MemoLogic.BUDGET_TOKENS + " tok 预算，本次未注入（请精简 设定.md）"
        }
        return b
    }

    /** P0-1(1214)：备忘行（kind=note），按 updated DESC 取前 4 条；facts 关时为空。 */
    fun noteLines(): List<String> {
        val out = ArrayList<String>()
        if (!injectOn() || files == null || !factsOn()) return out
        try {
            val rows = facts().noteRows(4)
            val nowMs = now()
            for (r in rows) {
                // M1(1215)：过期便签（until>0 且已过）默认不注入；M5：开关 memo.expireFilter 可翻转
                if (expireFilterOn() && r.until > 0 && nowMs > r.until) continue
                val line = FactLogic.line(r)
                if (line.jtrim().isNotEmpty()) out.add(line)
            }
        } catch (t: Throwable) {
            lastError = "备忘行读取失败：" + msg(t)
        }
        return out
    }

    /** M1(1215)：情景行（kind=episode），按 ts DESC 取前 4 条，带 [经历] MM-dd 标注；facts 关时为空。 */
    fun episodeLines(): List<String> {
        val out = ArrayList<String>()
        if (!injectOn() || files == null || !factsOn()) return out
        try {
            val rows = facts().episodeRows(4)
            for (r in rows) {
                val line = FactLogic.line(r)
                if (line.jtrim().isNotEmpty()) out.add(line)
            }
        } catch (t: Throwable) {
            lastError = "情景行读取失败：" + msg(t)
        }
        return out
    }

    /**
     * 常驻事实：不依赖问句命中的行；取 active 且 trust>=0.6，打分取前 MAX_RESIDENT 条；
     * 已在命中行里的跳过。facts 关时返回空。
     */
    fun residentLines(exclude: List<String>?): List<String> {
        val out = ArrayList<String>()
        if (!injectOn() || files == null || !factsOn()) return out
        try {
            val rows = facts().resident(now(), MemoNames.MAX_RESIDENT)
            val seen = HashSet<String>()
            if (exclude != null) seen.addAll(exclude)
            for (r in rows) {
                val line = FactLogic.line(r, "确")
                if (seen.add(line)) out.add(line)
            }
        } catch (t: Throwable) {
            lastError = "常驻事实读取失败：" + msg(t)
        }
        return out
    }

    /** 本轮命中行（带 [确]/[可能] 标记）。facts 关时退回 md 便签的二元组命中。 */
    fun hitLinesFor(query: String?): List<String> {
        val hits = ArrayList<String>()
        if (!injectOn() || files == null) return hits
        try {
            if (factsOn()) {
                val found = facts().search(query, now(), MemoLogic.MAX_HITS)
                if (found.isNotEmpty()) {
                    val key = sessionEpoch().toString() + "|" + Norm.text(query)
                    if (key != lastMarkKey) {
                        lastMarkKey = key
                        facts().markHits(found.map { it.row.id }, now())
                    }
                }
                for (h in found) hits.add(FactLogic.line(h.row, if (h.exact) "确" else "可能"))
            } else {
                hits.addAll(MemoLogic.rankHits(query, MemoLogic.entryLines(read(MemoNames.MEMORY)), MemoLogic.MAX_HITS))
            }
        } catch (t: Throwable) {
            lastError = "检索失败：" + msg(t)
        }
        return hits
    }

    /** 自动衰减归档——启动时跑一次。返回本次归档条数。 */
    fun lifecycleDecay(): Int {
        if (!factsOn() || files == null) return 0
        return try {
            facts().decay(now())
        } catch (t: Throwable) {
            0
        }
    }

    /** 从归档恢复一条事实。 */
    fun restoreArchived(ent: String?, pred: String?): Boolean {
        if (!factsOn() || files == null) {
            lastError = "恢复失败: facts 未开启"
            return false
        }
        return try {
            facts().restore(ent, pred, now()).isNotEmpty()
        } catch (t: Throwable) {
            lastError = "恢复失败: " + msg(t)
            false
        }
    }

    /* ---------------- 会话冻结与页面回显 ---------------- */

    /** 新对话/切换分段：页面调桥递增，注入缓存随之失效。 */
    fun bumpSession(): Int {
        sessionEpoch += 1
        return sessionEpoch
    }

    fun sessionEpoch(): Int = sessionEpoch

    fun injectTokens(): Int = lastInjectTok

    fun injectVersion(): Int = lastInjectVer

    fun injectText(): String = lastInjectText

    fun injectAt(): Long = lastInjectAt

    /** 最近一次规则写入时间（写入意图 → 下一轮刷新块）。 */
    fun writeStamp(): Long = writeStamp

    /** 注入端口回填：本轮实际注入的块。 */
    fun noteInject(b: MemoLogic.Block?, ver: Int) {
        lastInjectTok = b?.tokens ?: 0
        lastInjectVer = ver
        lastInjectText = b?.text ?: ""
        lastInjectAt = now()
    }

    /** 块版本：只跟 设定.md 内容走。 */
    fun blockVersion(): Int = versionFor(read(MemoNames.SETTING).jtrim())

    /* ---------------- 迁移 / 文件视图 ---------------- */

    /**
     * 一次性迁移：
     *  1) soul.md + user.md → 设定.md（旧件复制成 .bak，原件保留不删）；
     *  2) memory.md 条目行 → facts（其它行不管）；
     *  3) 记忆.md = facts 投影（双写起点），写完成标记，重跑 0 新增。
     */
    private fun migrateFactsV5() {
        val fs = files ?: return
        if (migrated) return
        // 先清历史重复待裁决行（标记失效期间每次启动重跑迁移会堆 pending）
        try {
            facts().dedupePending()
        } catch (t: Throwable) {
        }
        // 修「整行正文当 val」的遗留行（独立幂等标记）
        try {
            reparseLegacyOnce()
        } catch (t: Throwable) {
        }
        val flag = fileName(MemoNames.FLAG_MIGRATED)
        val flagLegacy = MemoNames.FLAG_MIGRATED
        if (fs.exists(flag) || fs.exists(flagLegacy)) {
            migrated = true
            return
        }
        val setting = read(MemoNames.SETTING)
        if (setting.jtrim().isEmpty()) {
            val soul = read(MemoNames.SOUL).jtrim()
            val user = read(MemoNames.USER).jtrim()
            var merged = soul
            if (user.isNotEmpty()) merged = if (soul.isEmpty()) user else "$soul\n$user"
            if (merged.jtrim().isNotEmpty()) writeAtomic(MemoNames.SETTING, merged)
        }
        backupLegacy(MemoNames.SOUL)
        backupLegacy(MemoNames.USER)
        backupLegacy(MemoNames.LEGACY_MEMORY)
        val legacy = read(MemoNames.LEGACY_MEMORY)
        val r = try {
            facts().migrateLegacy(legacy, now())
        } catch (t: Throwable) {
            lastError = "迁移失败：" + msg(t)
            return // 不写标记，下次再试
        }
        val detail = "lines=" + r.optInt("lines") + " inserted=" + r.optInt("inserted") +
            " same=" + r.optInt("same") + " failed=" + r.optInt("failed")
        if (!r.optBoolean("ok")) lastError = "迁移失败：" + r.optString("error")
        facts().syncMd()
        writeAtomic(MemoNames.FLAG_MIGRATED, now().toString() + " " + detail)
        migrated = true
    }

    /** 一次性重解析（独立于 v5 迁移标记）：按 memory.md 行格式修「整行正文当 val」的旧行。 */
    private fun reparseLegacyOnce() {
        val fs = files ?: return
        if (fs.exists(fileName(MemoNames.FLAG_REPARSED))) return
        // 旧 readRaw 语义：文件不存在 → ""（**非 null**），只有读异常才 null。
        // 所以「bak 不存在」也会走进 reparseLegacy("") 并写扫描标记，不能当缺源处理（golden 钉住）。
        var src: String? = readRawOrNull(fileName(MemoNames.LEGACY_MEMORY) + ".bak")
        var name = MemoNames.LEGACY_MEMORY + ".md.bak"
        if (src == null) {
            src = readRawOrNull(fileName(MemoNames.LEGACY_MEMORY))
            name = MemoNames.LEGACY_MEMORY + ".md"
        }
        if (src != null) {
            val r = facts().reparseLegacy(src, now())
            if (r.optBoolean("ok")) {
                writeAtomic(
                    MemoNames.FLAG_REPARSED,
                    now().toString() + " " + name + " scanned=" + r.optInt("scanned") + " fixed=" + r.optInt("fixed"),
                )
                facts().syncMd()
            } else {
                lastError = "val 重解析失败：" + r.optString("error")
            }
        } else {
            writeAtomic(MemoNames.FLAG_REPARSED, now().toString() + " no-source")
        }
    }

    /** 旧 readRaw：缺失 → ""，读异常 → null。 */
    private fun readRawOrNull(fullName: String): String? {
        val fs = files ?: return ""
        val out = fs.read(fullName)
        return when (out.status) {
            ReadStatus.OK -> out.text
            ReadStatus.MISSING -> ""
            ReadStatus.ERROR -> null
        }
    }

    /** 旧文件留档：soul.md → soul.md.bak（不删原件，回退 APK 时仍可读）。 */
    private fun backupLegacy(name: String) {
        val fs = files ?: return
        try {
            val src = fileName(name)
            if (!fs.exists(src)) return
            val bak = src + ".bak"
            if (fs.exists(bak)) return
            val out = fs.read(src)
            if (out.status == ReadStatus.OK) fs.write(bak, out.bytes, sync = false)
        } catch (t: Throwable) {
        }
    }

    /** 页面文件清单（7 个：设定/system/记忆可编辑，其余只读）。 */
    fun fileListJson(): JObj {
        val o = JObj()
        return try {
            o.put("ok", true)
            o.put("inject", injectOn())
            o.put("write", writeOn())
            o.put("facts", factsOn())
            o.put("extract", extractOn())
            o.put("error", lastError)
            val arr = JArr()
            val names = arrayOf(
                MemoNames.SETTING, MemoNames.SYSTEM, MemoNames.MEMORY, MemoNames.TODAY,
                MemoNames.ARCHIVAL, MemoNames.PROPOSALS, MemoNames.DELETED,
            )
            val edit = booleanArrayOf(true, true, true, false, false, false, false)
            for (i in names.indices) {
                // today/archival 清单行也走派生视图，行数/sha 与点开内容一致
                val txt = if (MemoNames.TODAY == names[i] || MemoNames.ARCHIVAL == names[i]) {
                    derivedText(names[i])
                } else {
                    read(names[i])
                }
                val len = files?.length(fileName(names[i])) ?: 0L
                val e = JObj()
                e.put("name", names[i])
                e.put("editable", edit[i])
                e.put("size", len)
                e.put("sha", sha256(txt))
                e.put("lines", txt.split("\n", ignoreCase = false, limit = 0).let { it.size })
                arr.put(e)
            }
            o.put("files", arr)
            val st = facts().stats()
            o.put("active", st.optLong0("active"))
            o.put("superseded", st.optLong0("superseded"))
            o.put("pending", st.optLong0("pending"))
            o.put("notes", st.optLong0("notes"))
            o.put("tokens", MemoLogic.estTokens(read(MemoNames.SETTING)))
            try {
                o.put("resident", residentLines(null).size)
            } catch (t: Throwable) {
                o.put("resident", 0)
            }
            // 本轮注入回显
            o.put("inject_tok", lastInjectTok)
            o.put("inject_ver", lastInjectVer)
            o.put("inject_at", lastInjectAt)
            o.put("inject_text", lastInjectText)
            o.put("session_epoch", sessionEpoch)
            o
        } catch (t: Throwable) {
            err(o, t)
        }
    }

    private fun known(name: String?): Boolean = MemoNames.SETTING == name || MemoNames.SYSTEM == name ||
        MemoNames.MEMORY == name || MemoNames.TODAY == name || MemoNames.ARCHIVAL == name ||
        MemoNames.PROPOSALS == name || MemoNames.DELETED == name

    /**
     * today.md / archival.md 是派生只读视图——由 facts 表实时渲染，磁盘文件保持空占位不写。
     */
    fun derivedText(name: String): String {
        val sb = StringBuilder()
        if (MemoNames.TODAY == name) {
            sb.append("[派生只读] 当天有更新的事实（实时取自 facts 表，磁盘文件不写）\n")
            val rows = facts().updatedSince(startOfTodayMs())
            for (r in rows) sb.append(FactLogic.line(r)).append('\n')
        } else if (MemoNames.ARCHIVAL == name) {
            sb.append("[派生只读] 被新值取代的历史事实（归档，实时取自 facts 表）\n")
            val rows = facts().supersededRows(100)
            for (r in rows) sb.append(FactLogic.line(r)).append('\n')
        }
        return sb.toString()
    }

    /** 本地当天零点毫秒值。 */
    private fun startOfTodayMs(tz: TimeZone = TimeZone.currentSystemDefault()): Long {
        return try {
            val d: LocalDate = Clock.System.now().toLocalDateTime(tz).date
            d.atStartOfDayIn(tz).toEpochMilliseconds()
        } catch (t: Throwable) {
            now() - 86400000L
        }
    }

    fun fileGet(name: String?): JObj {
        val o = JObj()
        return try {
            if (!known(name)) {
                o.put("ok", false)
                o.put("error", "未知文件")
                return o
            }
            val txt = if (MemoNames.TODAY == name || MemoNames.ARCHIVAL == name) derivedText(name!!) else read(name!!)
            o.put("ok", true)
            o.put("name", name)
            o.put("text", txt)
            o.put("editable", MemoNames.SETTING == name || MemoNames.SYSTEM == name || MemoNames.MEMORY == name)
            o.put("sha", sha256(txt))
            o.put("error", lastError)
            o
        } catch (t: Throwable) {
            err(o, t)
        }
    }

    /**
     * 保存文件。设定 → 整段覆盖；system → S0 覆盖；记忆 → 按行 diff 回写 facts。
     * sha 不一致 = 期间有自动写入 → 提示刷新，不覆盖。
     */
    fun fileSave(name: String?, text: String?, expectSha: String?): JObj {
        var o = JObj()
        return try {
            if (!known(name)) {
                o.put("ok", false)
                o.put("error", "未知文件")
                return o
            }
            if (MemoNames.SETTING != name && MemoNames.SYSTEM != name && MemoNames.MEMORY != name) {
                o.put("ok", false)
                o.put("error", "$name.md 是只读文件")
                return o
            }
            val cur = read(name!!)
            if (expectSha != null && expectSha.isNotEmpty() && expectSha != sha256(cur)) {
                o.put("ok", false)
                o.put("needRefresh", true)
                o.put("error", "文件已被自动更新，请先刷新再改")
                return o
            }
            if (MemoNames.SETTING == name) {
                val ok = writeAtomic(MemoNames.SETTING, text ?: "")
                o.put("ok", ok)
                if (!ok) o.put("error", lastError)
            } else if (MemoNames.SYSTEM == name) {
                val t = text ?: ""
                val ok = writeAtomic(MemoNames.SYSTEM, t)
                o.put("ok", ok)
                o.put("defaultFallback", t.jtrim().isEmpty())
                if (!ok) o.put("error", lastError)
            } else {
                o = facts().saveFromMd(text, now())
            }
            o
        } catch (t: Throwable) {
            err(o, t)
        }
    }

    /** 还原：记忆 → 以库为准重渲染；其它 → 用 .bak。 */
    fun fileRevert(name: String?): JObj {
        val o = JObj()
        return try {
            if (!known(name)) {
                o.put("ok", false)
                o.put("error", "未知文件")
                return o
            }
            if (MemoNames.MEMORY == name) {
                val ok = facts().syncMd()
                o.put("ok", ok)
                if (!ok) o.put("error", lastError)
                return o
            }
            val fs = files ?: run {
                o.put("ok", false)
                o.put("error", "存储不可用")
                return o
            }
            val bak = fileName(name!!) + ".bak"
            if (!fs.exists(bak)) {
                o.put("ok", false)
                o.put("error", "没有可还原的备份")
                return o
            }
            val s = fs.read(bak)
            if (s.status != ReadStatus.OK) {
                o.put("ok", false)
                o.put("error", "备份读取失败")
                return o
            }
            val ok = writeAtomic(name, s.text)
            o.put("ok", ok)
            if (!ok) o.put("error", lastError)
            o
        } catch (t: Throwable) {
            err(o, t)
        }
    }

    /* ---------------- 条目管理 ---------------- */

    fun today(): String = Norm.mmdd(now())

    /**
     * 规则写入：抽到 → 写事实库（facts 开）或 memory.md（facts 关）；低置信进 proposals。
     * 返回写入的条目行或 null（不是记忆类输入必须静默）。
     */
    fun considerRule(text: String?): String? {
        if (!writeOn()) return null
        val r = MemoLogic.extractRule(text) ?: return null
        val line = MemoLogic.formatEntry(r.category, today(), r.text, "chat")
        if (r.lowConfidence) {
            val p = read(MemoNames.PROPOSALS)
            val np = if (p.jtrim().isEmpty()) "$line\n" else p.jtrim() + "\n" + line + "\n"
            if (!writeAtomic(MemoNames.PROPOSALS, np)) return null
            writeStamp = now() // 写入意图 → 下轮刷新注入块
            return line
        }
        if (factsOn()) {
            var ent = Norm.entityIn(r.text)
            if (ent.isEmpty()) ent = "我"
            var pred = Norm.predicateIn(r.text)
            if (pred.isEmpty()) pred = FactLogic.catOfLine(line)
            var ts = 0L
            val times = arrayOf("今天", "昨天", "前天", "明天", "后天", "上周", "下周", "上个月", "下个月", "明年")
            for (w in times) {
                if (ts == 0L && r.text.contains(w)) ts = Norm.isoToMs(Norm.date(w, now()))
            }
            val id = facts().put(
                ent, pred, r.text, r.text, FactLogic.kindOf(r.category),
                "chat", "", 0.6, ts, now(),
            )
            if (id.isEmpty()) return null
            writeStamp = now()
            return FactLogic.line(facts().byId(id))
        }
        val md = read(MemoNames.MEMORY)
        val next = MemoLogic.appendOrMerge(md, line)
        if (!writeAtomic(MemoNames.MEMORY, next)) return null
        writeStamp = now()
        return line
    }

    /** 抽取器产出的提案批量入库（全部进 proposals）。返回真实新增条数。 */
    fun addProposals(lines: List<String>?): Int {
        if (lines == null || lines.isEmpty()) return 0
        var md = read(MemoNames.PROPOSALS)
        var added = 0
        for (raw in lines) {
            if (raw.jtrim().isEmpty()) continue
            val next = MemoLogic.appendOrMerge(md, raw.jtrim())
            if (next == md) continue
            added++
            md = next
        }
        if (added == 0) return 0
        if (!writeAtomic(MemoNames.PROPOSALS, md)) {
            lastError = MemoNames.PROPOSALS + ".md 写入失败，抽取结果未保存"
            return 0
        }
        writeStamp = now()
        return added
    }

    /** 记忆页「清空事实层」用：候选文件一并清空（否则候选还挂着已删事实）。 */
    fun clearProposals(): Boolean = try {
        writeAtomic(MemoNames.PROPOSALS, "")
    } catch (t: Throwable) {
        lastError = "清空候选失败：" + (t.message ?: t::class.simpleName ?: "Throwable")
        false
    }

    fun listJson(): JObj {
        val o = JObj()
        return try {
            o.put("ok", true)
            o.put("inject", injectOn())
            o.put("write", writeOn())
            o.put("extract", extractOn())
            o.put("error", lastError)
            val entries = JArr()
            val lines = MemoLogic.entryLines(read(MemoNames.MEMORY))
            for ((i, l) in lines.withIndex()) {
                val e = JObj()
                e.put("i", i)
                e.put("line", l)
                e.put("text", MemoLogic.bodyOf(l))
                entries.put(e)
            }
            o.put("entries", entries)
            val props = JArr()
            val pl = MemoLogic.entryLines(read(MemoNames.PROPOSALS))
            for ((i, l) in pl.withIndex()) {
                val e = JObj()
                e.put("i", i)
                e.put("line", l)
                e.put("text", MemoLogic.bodyOf(l))
                props.put(e)
            }
            o.put("proposals", props)
            try {
                val setting = read(MemoNames.SETTING).jtrim()
                val blk = MemoLogic.build(setting, "", null, versionFor(setting))
                o.put("tokens", blk?.tokens ?: 0)
                o.put("tokens_skipped", blk?.skipped ?: false)
            } catch (t: Throwable) {
                o.put("tokens", 0)
                o.put("tokens_skipped", false)
            }
            o.put("deleted", deletedJson())
            o.put("soul", read(MemoNames.SETTING).jtrim().isNotEmpty())
            o.put("user", false)
            o
        } catch (t: Throwable) {
            err(o, t)
        }
    }

    private fun deletedJson(): JArr {
        val arr = JArr()
        try {
            val lines = read(MemoNames.DELETED).split("\n")
            val n = now()
            for (line in lines) {
                val l = line.jtrim()
                if (!l.startsWith("- ")) continue
                val sp = l.indexOf(' ')
                val ts = try {
                    l.substring(2, sp).toLong()
                } catch (t: Throwable) {
                    continue
                }
                if (n - ts > UNDO_MS) continue
                val e = JObj()
                e.put("ts", ts)
                e.put("line", l.substring(sp + 1))
                e.put("text", MemoLogic.bodyOf(l.substring(sp + 1)))
                arr.put(e)
            }
        } catch (t: Throwable) {
        }
        return arr
    }

    /** @deprecated 事实库启用时此路径会与库脱节，仅作回落。 */
    fun saveEntry(index: Int, newText: String?): Boolean {
        if (factsOn()) {
            lastError = "事实库已启用，请在 记忆.md 中编辑"
            return false
        }
        val md = read(MemoNames.MEMORY)
        val old = MemoLogic.entryAt(md, index) ?: run {
            lastError = "条目不存在"
            return false
        }
        val cat = categoryOf(old)
        val line = MemoLogic.formatEntry(cat, dateOf(old), newText, srcOf(old))
        val next = MemoLogic.replaceEntry(md, index, line) ?: run {
            lastError = "条目定位失败"
            return false
        }
        return writeAtomic(MemoNames.MEMORY, next)
    }

    fun deleteEntry(index: Int): Boolean {
        val md = read(MemoNames.MEMORY)
        val old = MemoLogic.entryAt(md, index) ?: run {
            lastError = "条目不存在"
            return false
        }
        val next = MemoLogic.removeEntry(md, index) ?: run {
            lastError = "条目定位失败"
            return false
        }
        if (!writeAtomic(MemoNames.MEMORY, next)) return false
        val del = read(MemoNames.DELETED)
        val line = "- " + now() + " " + old
        val nd = if (del.jtrim().isEmpty()) "$line\n" else del.jtrim() + "\n" + line + "\n"
        return writeAtomic(MemoNames.DELETED, nd)
    }

    /** 撤销最近一次删除（按时间倒序第一条 7 天内的）。 */
    fun undoLastDelete(): Boolean {
        val del = read(MemoNames.DELETED)
        val lines: MutableList<String?> = del.split("\n", limit = 0).toMutableList()
        val n = now()
        var pick = -1
        var pickTs = 0L
        var pickLine: String? = null
        for ((i, raw) in lines.withIndex()) {
            val l = raw?.jtrim() ?: ""
            if (!l.startsWith("- ")) continue
            val sp = l.indexOf(' ')
            val ts = try {
                l.substring(2, sp).toLong()
            } catch (t: Throwable) {
                continue
            }
            if (n - ts > UNDO_MS) continue
            if (pick < 0 || ts > pickTs) {
                pick = i
                pickTs = ts
                pickLine = l.substring(sp + 1)
            }
        }
        val pl = pickLine ?: run {
            lastError = "没有可撤销的删除"
            return false
        }
        val md = read(MemoNames.MEMORY)
        val next = MemoLogic.appendOrMerge(md, pl)
        if (!writeAtomic(MemoNames.MEMORY, next)) return false
        lines[pick] = null
        val sb = StringBuilder()
        for (l in lines) {
            if (l == null || l.jtrim().isEmpty()) continue
            sb.append(l).append('\n')
        }
        return writeAtomic(MemoNames.DELETED, sb.toString())
    }

    /** 清掉 7 天前的删除记录。 */
    fun purgeDeleted(): Int {
        val del = read(MemoNames.DELETED)
        val lines = del.split("\n", limit = 0)
        val n = now()
        val sb = StringBuilder()
        var removed = 0
        for (raw in lines) {
            val l = raw.jtrim()
            if (!l.startsWith("- ")) continue
            val sp = l.indexOf(' ')
            val ts = try {
                l.substring(2, sp).toLong()
            } catch (t: Throwable) {
                continue
            }
            if (n - ts > UNDO_MS) {
                removed++
                continue
            }
            sb.append(l).append('\n')
        }
        if (removed > 0) writeAtomic(MemoNames.DELETED, sb.toString())
        return removed
    }

    /** 采纳提案：偏好/事实进 memory；身份类进 设定.md。 */
    fun acceptProposal(index: Int): Boolean {
        val md = read(MemoNames.PROPOSALS)
        val line = MemoLogic.entryAt(md, index) ?: run {
            lastError = "提案不存在"
            return false
        }
        val next = MemoLogic.removeEntry(md, index) ?: return false
        val body = ExtractLogic.stripConf(MemoLogic.bodyOf(line))
        val cat = categoryOf(line)
        // 身份/偏好类是「设定」范畴 → 优先写 设定.md，不再被 facts 表分走
        val toUser = "身份" == cat || "偏好" == cat
        if (factsOn() && !toUser) {
            var ent = Norm.entityIn(body)
            if (ent.isEmpty()) ent = "我"
            var pred = Norm.predicateIn(body)
            if (pred.isEmpty()) pred = cat
            // llm 来源提案采纳 trust=0.85；规则式/其他来源维持 1.0
            val trust = if ("llm" == srcOf(line)) RouteLogic.TRUST_ACCEPTED else 1.0
            val id = facts().put(ent, pred, body, body, FactLogic.kindOf(cat), "user", "proposal", trust, 0, now())
            if (id.isEmpty()) return false
            return writeAtomic(MemoNames.PROPOSALS, next)
        }
        val target = if (toUser) MemoNames.SETTING else MemoNames.MEMORY
        val cur = read(target)
        val nc = MemoLogic.appendOrMerge(cur, line)
        if (!writeAtomic(target, nc)) return false
        return writeAtomic(MemoNames.PROPOSALS, next)
    }

    fun ignoreProposal(index: Int): Boolean {
        val md = read(MemoNames.PROPOSALS)
        val line = MemoLogic.entryAt(md, index) ?: run {
            lastError = "提案不存在"
            return false
        }
        val next = MemoLogic.removeEntry(md, index) ?: return false
        return writeAtomic(MemoNames.PROPOSALS, next)
    }

    /** 用户手写 user（soul 只读：本方法只允许 user）。 */
    fun saveUserNote(text: String?): Boolean = writeAtomic(MemoNames.USER, text ?: "")

    /** 当前稳定区 token（记忆页展示用）。 */
    fun prefixTokens(): Int = MemoLogic.estTokens(read(MemoNames.SETTING))

    fun rawEntries(): List<String> = MemoLogic.entryLines(read(MemoNames.MEMORY))

    companion object {
        private const val UNDO_MS = 7L * 24 * 3600 * 1000

        fun sha256(s: String): String = Sha256.hex(s)

        private fun categoryOf(line: String): String {
            val a = line.indexOf('[')
            val b = line.indexOf(']', a)
            return if (a >= 0 && b > a) line.substring(a + 1, b).jtrim() else "事实"
        }

        private fun dateOf(line: String): String {
            val a = line.indexOf("] ")
            if (a < 0) return ""
            val rest = line.substring(a + 2).jtrim()
            return if (rest.length >= 5) rest.substring(0, 5) else ""
        }

        private fun srcOf(line: String): String {
            val i = line.lastIndexOf("(src:")
            if (i < 0) return "user"
            val j = line.indexOf(')', i)
            val s = line.substring(i + 5, if (j < 0) line.length else j).jtrim()
            return if (s.isEmpty()) "user" else s
        }

        private fun err(o: JObj, t: Throwable): JObj {
            try {
                o.put("ok", false)
                o.put("error", t::class.simpleName + ": " + msg(t))
            } catch (_: Throwable) {
            }
            return o
        }
    }
}

private fun msg(t: Throwable): String = t.message ?: t.toString()

/** org.json optLong 的等价：非数值返回 def。 */
private fun JObj.optLong0(key: String, def: Long = 0L): Long {
    val v = opt(key) ?: return def
    return when (v) {
        is Number -> v.toLong()
        is String -> v.toLongOrNull() ?: def
        else -> def
    }
}
