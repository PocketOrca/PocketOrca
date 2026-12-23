package com.pocketorca.bot.core.tools

import com.pocketorca.bot.core.L

import com.pocketorca.bot.core.json.JObj
import com.pocketorca.bot.core.json.parseJson
import com.pocketorca.bot.core.memo.ChatStore
import com.pocketorca.bot.core.memo.FactStore
import com.pocketorca.bot.core.memo.Norm
import com.pocketorca.bot.core.port.MemoFiles
import com.pocketorca.bot.core.port.ReadStatus
import kotlinx.datetime.Clock
import kotlinx.datetime.TimeZone
import kotlinx.datetime.isoDayNumber
import kotlinx.datetime.toLocalDateTime

/**
 * v0.1.0 五个内置工具（BRIEF：now / calc / note / remember / recall_chat，免配置）。
 *
 * 共同约定：返回纯文本人话；参数缺失/非法也说清楚哪里不对。工具都做成纯函数 + 端口注入，
 * 便于单测（时钟、文件层、FactStore、ChatStore 都能换成测试实现）。
 */
object BuiltinTools {

    /** 便签文件逻辑名（便签属产物层，不进记忆.md）。 */
    const val NOTES_FILE = "便签.md"

    /** 一次最多返回的便签/历史条数（防小模型上下文被灌爆）。 */
    const val LIST_LIMIT = 30

    /** 算式里出现日期（2026-12-13 / 2026/12/13 / 2026年12月13日）就拒：日期算术不在 calc 能力内。 */
    private val DATE_IN_EXPR = Regex("""\d{4}\s*[-/.年]\s*\d{1,2}\s*[-/.月]\s*\d{1,2}\s*日?""")

    fun all(
        files: MemoFiles?,
        facts: FactStore?,
        chat: ChatStore?,
        now: () -> Long = { Clock.System.now().toEpochMilliseconds() },
        tz: TimeZone = TimeZone.currentSystemDefault(),
        artifacts: com.pocketorca.bot.core.memo.ArtifactStore? = null,
    ): List<ToolSpec> = listOfNotNull(
        nowTool(now, tz),
        calcTool(),
        noteTool(files, now, tz),
        rememberTool(facts, now),
        recallChatTool(chat, tz),
        readChatTool(chat, artifacts, tz),
        artifacts?.let { saveArtifactTool(it) },
        artifacts?.let { listArtifactsTool(it) },
        artifacts?.let { readArtifactTool(it) },
    )

    /* ------------------------------ now ------------------------------ */

    fun nowTool(now: () -> Long, tz: TimeZone = TimeZone.currentSystemDefault()): ToolSpec = ToolSpec(
        name = "now",
        description = L("获取当前日期、时间和星期。用户问今天几号/现在几点/今天星期几时必须调用，不要猜。","Get the current date, time and weekday. MUST call this when the user asks what date/time/day it is — never guess."),
        parameters = schema(emptyMap(), emptyList()),
        handler = {
            val dt = instantText(now(), tz)
            "现在是 " + dt
        },
    )

    /* ------------------------------ calc ------------------------------ */

    fun calcTool(): ToolSpec = ToolSpec(
        name = "calc",
        description = L("计算算术表达式，支持 + - * / % 括号和 ^ 乘方，可带百分号（如 15%）。涉及数字计算时必须调用，不要心算。","Evaluate an arithmetic expression; supports + - * / % parentheses ^ and percent (e.g. 15%). MUST call for any numeric calculation — never do mental math."),
        parameters = schema(
            mapOf("expr" to ("string" to L("要计算的算式，例如 (1280+360)*0.8 或 5000*3%","The expression, e.g. (1280+360)*0.8 or 5000*3%"))),
            listOf("expr"),
        ),
        handler = { args ->
            val expr = args.optString("expr", "").trim()
            if (expr.isEmpty()) {
                throw ToolFailure("需要提供 expr 参数（要计算的算式）。")
            } else if (DATE_IN_EXPR.containsMatchIn(expr)) {
                // 实测事故（1213 真机）：模型拿「2026-12-13 + 2」调 calc，被当成 2026-12-13 减 2 → 2003，
                // 差点把垃圾数字写进回答。日期一律拒，引导用 now。
                "这是日期，不是算式；calc 只做加减乘除。要看今天是几号/星期几请用 now 工具。"
            } else {
                try {
                    "= " + Calc.evalText(expr)
                } catch (e: Calc.ExprError) {
                    "算式有误：" + (e.message ?: "无法计算")
                }
            }
        },
    )

    /* ------------------------------ note ------------------------------ */

    fun noteTool(
        files: MemoFiles?,
        now: () -> Long,
        tz: TimeZone = TimeZone.currentSystemDefault(),
    ): ToolSpec = ToolSpec(
        name = "note",
        description = L("记便签：把用户要求记住的琐事、清单、购物项写进便签本。action=add 追加（需 text），action=list 查看已有便签。","Sticky notes: save small notes, lists or shopping items. action=add to append (needs text), action=list to view existing notes."),
        parameters = schema(
            mapOf(
                "action" to ("string" to L("add 追加 / list 查看，默认 add","add to append / list to view, default add")),
                "text" to ("string" to L("要记的便签内容（action=add 时必填）","The note content (required when action=add)")),
            ),
            emptyList(),
        ),
        handler = { args ->
            val action = args.optString("action", "add").trim().ifEmpty { "add" }
            if (files == null) {
                "便签功能不可用（文件层未就绪）。"
            } else if (action == "list") {
                val lines = readLines(files).takeLast(LIST_LIMIT)
                if (lines.isEmpty()) "便签本是空的。" else "便签本（最近 ${lines.size} 条）：\n" + lines.joinToString("\n")
            } else {
                val text = args.optString("text", "").trim()
                if (text.isEmpty()) {
                    throw ToolFailure("要记什么？请提供 text 参数。")
                } else {
                    val line = "[" + instantText(now(), tz).take(16) + "] " + text
                    val old = readLines(files)
                    val joined = (old + line).joinToString("\n") + "\n"
                    if (files.write(NOTES_FILE, joined.encodeToByteArray(), sync = true)) {
                        "已记到便签：" + text
                    } else {
                        "便签写入失败，请稍后再试。"
                    }
                }
            }
        },
    )

    /* ---------------------------- remember ---------------------------- */

    fun rememberTool(facts: FactStore?, now: () -> Long): ToolSpec = ToolSpec(
        name = "remember",
        description = L("长期记住一条事实（跨会话有效）。content 用一句完整的话，例如「我的生日是3月5日」。可选 ent（关于谁，默认我）和 pred（属性名）。","Remember a fact long-term (survives across sessions). content = one complete sentence, e.g. \"My birthday is March 5\". Optional ent (whom it is about, default me) and pred (attribute name)."),
        parameters = schema(
            mapOf(
                "content" to ("string" to L("要记住的事实，一句话，例如：我对花生过敏","The fact to remember, one sentence, e.g. \"I am allergic to peanuts\"")),
                "ent" to ("string" to L("实体：这条事实关于谁/什么，默认「我」","Entity: whom/what the fact is about, default \"me\"")),
                "pred" to ("string" to L("属性名，例如 生日/手机号/居住地，可省略","Attribute name, e.g. birthday/phone/city (optional)")),
                "until" to ("string" to L("可选：便签有效期（如 周五 / 明天 / 2026-12-20），不填=不过期","Optional: note expiry (e.g. Friday / tomorrow / 2026-12-20); empty = never expires")),
            ),
            listOf("content"),
        ),
        handler = { args ->
            val content = args.optString("content", "").trim()
            if (content.isEmpty()) {
                throw ToolFailure("要记住什么？请提供 content 参数。")
            } else if (facts == null) {
                "记忆功能不可用（数据库未就绪）。"
            } else {
                // P0-1(1214)：抽得到谓词走结构化 fact；抽不到走 note 容器（v2 索引按 kind 分流，不再互相吞）
                val predRaw = args.optString("pred", "").trim()
                // P0-1(1214)：显式 pred 直接用；没给才探测（探测不到走 note 容器，v2 索引按 kind 分流）
                // vc74：探测到谓词时把整句剥成 ent/pred/val —— 旧行为 val=整句
                //（实锤：(我,生日,我女儿的生日是三月十八)），拆不动（splitSentence=null）才回落旧行为。
                val split = if (predRaw.isEmpty()) Norm.splitSentence(content) else null
                val ent = split?.first ?: args.optString("ent", "").trim().ifEmpty { "我" }
                val pred = predRaw.ifEmpty { split?.second ?: com.pocketorca.bot.core.memo.Norm.predicateIn(content) }
                val valRaw = split?.third ?: content
                val structured = pred.isNotEmpty() && pred != "备忘"
                // M1(1215)：带时间词（今天/明天/下周/X月X日）→ episode；带时间但不带谓词的陈述句归情景层
                val timeWord = if (structured) "" else com.pocketorca.bot.core.memo.Norm.timeWordIn(content)
                val kind = when {
                    structured -> "fact"
                    timeWord.isNotEmpty() -> "episode"
                    else -> "note"
                }
                val nowMs = now()
                val untilRaw = args.optString("until", "").trim()
                var until = 0L
                var suffix = ""
                if (untilRaw.isNotEmpty()) {
                    if (kind == "note") {
                        until = com.pocketorca.bot.core.memo.Norm.untilMs(untilRaw, nowMs)
                        suffix = if (until > 0) {
                            "（有效期至 " + com.pocketorca.bot.core.memo.Norm.mmdd(until - 86_400_000L) + "）"
                        } else {
                            "（未设过期：认不出「$untilRaw」）"
                        }
                    } else {
                        suffix = "（不是便签，未设过期）"
                    }
                }
                val id = facts.put(
                    entRaw = ent,
                    predRaw = if (structured) pred else "",
                    valRaw = valRaw,
                    alias = content,
                    kind = kind,
                    src = "tool",
                    srcRef = "",
                    trust = 0.8,
                    ts = 0L,
                    nowMs = nowMs,
                    until = until,
                )
                if (id.isEmpty()) {
                    "记住失败：" + facts.lastError().ifEmpty { "写入被拒绝" }
                } else if (structured) {
                    "已记住：$ent · $pred = $valRaw$suffix"
                } else {
                    "已记住：$content$suffix"
                }
            }
        },
    )

    /* --------------------------- recall_chat --------------------------- */

    fun recallChatTool(chat: ChatStore?, tz: TimeZone = TimeZone.currentSystemDefault()): ToolSpec = ToolSpec(
        name = "recall_chat",
        description = L("在过去的聊天记录里按关键词搜索，用于回答「之前说过什么」。query 必须是具体实词：地点、人名或事情（如「出差」「杭州」「快递」），不要用「去」「哪」「之前」这类虚词，也不要填整句问题。示例：{\"query\":\"出差 杭州\"} 对；{\"query\":\"之前去过哪里\"} 错（整句+虚词，查不到）。","Search past chat history by keywords, to answer \"what was said before\". query must be concrete content words: a place, person or thing (e.g. \"business trip Hangzhou\"). No filler words (was/went/where/that), no full questions. Good: {\"query\":\"business trip Hangzhou\"}; bad: {\"query\":\"where did I go before\"}."),
        parameters = schema(
            mapOf("query" to ("string" to L("搜索关键词，例如 出差 或 车险","Search keywords, e.g. business trip"))),
            listOf("query"),
        ),
        handler = { args ->
            val query = args.optString("query", "").trim()
            if (query.isEmpty()) {
                throw ToolFailure("请提供要搜索的关键词 query。")
            } else if (chat == null) {
                "聊天记录搜索不可用（数据库未就绪）。"
            } else {
                // 多关键词：小模型常传「出差 杭州」这种空格串，单串 LIKE 会空手而归 → 拆词 OR 检索，按命中词数排序。
                val rawKeys = query.split(' ', '　', '，', ',', '、', ';', '；', '/')
                    .map { it.trim() }.filter { it.isNotEmpty() }.distinct().take(6)
                // 虚词/问句词做不出有效检索（实测 4B 会传「之前」），先剔掉；全被剔光就要求换词。
                val keys = rawKeys.filter { it !in STOP_WORDS }.take(4)
                if (keys.isEmpty()) {
                    // 全虚词：直接给最近对话兜底，别让模型空手编造。
                    "关键词「$query」太笼统，查不到具体内容。最近的对话是：\n" + recentLines(chat, tz, 5)
                } else {
                    val scored = LinkedHashMap<Long, Pair<ChatStore.MsgHit, Int>>()
                    for (k in keys) {
                        for (h in chat.searchHits(k, LIST_LIMIT)) {
                            val old = scored[h.id]
                            scored[h.id] = if (old == null) (h to 1) else (old.first to old.second + 1)
                        }
                    }
                    val hits = scored.values
                        .sortedWith(compareByDescending<Pair<ChatStore.MsgHit, Int>> { it.second }.thenByDescending { it.first.ts })
                        .map { it.first }
                        .let { dedupeByContent(it) }
                        .take(LIST_LIMIT)
                    if (hits.isEmpty()) {
                        // 4B 实测：空结果只说「没找到」会触发编造（曾答「你去过杭州。」）；必须给可依据的原文兜底。
                        "没有找到含「$query」的历史消息。不要编造；最近的对话是：\n" + recentLines(chat, tz, 5)
                    } else {
                        val sb = StringBuilder("找到 ${hits.size} 条含「$query」的历史消息：\n")
                        for (h in hits) {
                            val who = if (h.role == "user") "用户" else "助手"
                            val text = if (h.content.length > 160) h.content.take(160) + "…" else h.content
                            // M3：每条命中附指针 chat/<cid>#<msgId>（可被 read_chat 解析回原文）
                            sb.append("- [").append(shortTime(h.ts, tz)).append("] chat/").append(h.cid).append('#')
                                .append(h.id).append(' ').append(who).append("：").append(text).append('\n')
                        }
                        sb.append("（文本截断至 160 字；要完整原文调用 read_chat{cid, msg_id}）\n")
                        sb.toString().trimEnd()
                    }
                }
            }
        },
    )

    /* ------------------------------ helpers ------------------------------ */

    /**
     * vc61：模型常把标题行写进正文（真机实据「题目：冬之韵\n\n冬日的阳光…」）。
     * 首行若只是标题本身（「题目：X」「标题：X」「# X」或裸标题）且和 title 一致 → 去掉该行，
     * 避免产物正文重复标题。不一致则原样保留（不猜）。
     */
    private val TITLE_LINE = Regex("^(?:#+\\s*)?(?:题目|标题)\\s*[：:]\\s*(.+)$")

    internal fun stripTitleLine(content: String, title: String): String {
        val t = title.trim()
        if (t.isEmpty() || content.isEmpty()) return content
        val lines = content.lines()
        val first = lines.firstOrNull()?.trim() ?: return content
        val m = TITLE_LINE.matchEntire(first)
        val cand = (m?.groupValues?.get(1) ?: first.replace(Regex("^#+\\s*"), "")).trim()
        if (cand != t) return content
        val rest = lines.drop(1).dropWhile { it.isBlank() }
        if (rest.isEmpty()) return content
        return rest.joinToString("\n")
    }

    /** 检索无效的虚词/问句词（4B 实测会把整句里的「之前」当关键词传进来）。 */
    internal val STOP_WORDS = setOf(
        "之前", "以前", "上次", "上次说", "刚才", "说过", "说", "过", "什么", "啥",
        "哪", "哪里", "哪儿", "去哪", "哪个", "谁", "什么时候", "多久", "多少",
        "吗", "呢", "吧", "啊", "呀", "的", "了", "我", "你", "他", "她", "它",
        "记得", "记不记得", "还记不记得", "回忆", "一下", "请问", "帮我", "查", "找",
    )

    internal fun instantText(ms: Long, tz: TimeZone): String {
        val d = kotlinx.datetime.Instant.fromEpochMilliseconds(ms).toLocalDateTime(tz)
        return pad(d.year, 4) + "-" + pad(d.monthNumber, 2) + "-" + pad(d.dayOfMonth, 2) + " " +
            pad(d.hour, 2) + ":" + pad(d.minute, 2) + ":" + pad(d.second, 2) + " " + week(d.dayOfWeek.isoDayNumber)
    }

    private fun shortTime(ms: Long, tz: TimeZone): String {
        if (ms <= 0) return "未知时间"
        val d = kotlinx.datetime.Instant.fromEpochMilliseconds(ms).toLocalDateTime(tz)
        return pad(d.monthNumber, 2) + "-" + pad(d.dayOfMonth, 2) + " " + pad(d.hour, 2) + ":" + pad(d.minute, 2)
    }

    private fun pad(v: Int, n: Int): String = v.toString().padStart(n, '0')

    private fun week(iso: Int): String = when (iso) {
        1 -> "星期一"; 2 -> "星期二"; 3 -> "星期三"; 4 -> "星期四"
        5 -> "星期五"; 6 -> "星期六"; else -> "星期日"
    }

    private fun readLines(files: MemoFiles): List<String> {
        val out = files.read(NOTES_FILE)
        if (out.status == ReadStatus.MISSING || out.status == ReadStatus.ERROR) return emptyList()
        return out.text.split('\n').map { it.trimEnd('\r') }.filter { it.isNotBlank() }
    }

    private fun recentLines(chat: ChatStore, tz: TimeZone, n: Int): String {
        val turns = chat.all().filter { (it.role == "user" || it.role == "assistant") && it.content.isNotBlank() }.takeLast(n)
        if (turns.isEmpty()) return "（暂无历史对话）"
        val sb = StringBuilder()
        for (t in turns) {
            val who = if (t.role == "user") "用户" else "助手"
            val text = if (t.content.length > 60) t.content.take(60) + "…" else t.content
            sb.append("- [").append(shortTime(t.ts, tz)).append("] ").append(who).append("：").append(text).append('\n')
        }
        return sb.toString().trimEnd()
    }

    /* ------------------------- 产物层三工具（M2） ------------------------- */

    fun saveArtifactTool(artifacts: com.pocketorca.bot.core.memo.ArtifactStore): ToolSpec = ToolSpec(
        name = "save_artifact",
        description = L("把写好的长文/清单/文档存成产物（跨会话可回读）。标题、类型（article 文章 / list 清单 / doc 文档 / translation 译文）、正文。","Save a finished article/list/document as an artifact (re-read across sessions). Needs title, kind (article/list/doc/translation) and full content."),
        parameters = schema(
            mapOf(
                "title" to ("string" to L("产物标题，简短","Artifact title, short")),
                "kind" to ("string" to L("类型：article / list / doc / translation，可省略","Kind: article / list / doc / translation (optional)")),
                "content" to ("string" to L("完整正文","Full content")),
            ),
            listOf("title", "content"),
        ),
        handler = { args ->
            val title = args.optString("title", "").trim()
            val content = stripTitleLine(args.optString("content", ""), title)
            if (title.isEmpty()) throw ToolFailure("请提供 title 参数（产物标题）。")
            if (content.isEmpty()) throw ToolFailure("请提供 content 参数（产物正文）。")
            val item = artifacts.save(title, args.optString("kind", ""), content)
            if (item == null) {
                throw ToolFailure("保存失败：" + artifacts.lastError().ifEmpty { "未知原因" })
            } else {
                "已保存：" + item.title + "（artifact:" + item.id + " #" + item.hash.take(8) + "）"
            }
        },
    )

    fun listArtifactsTool(artifacts: com.pocketorca.bot.core.memo.ArtifactStore): ToolSpec = ToolSpec(
        name = "list_artifacts",
        description = L("列出已保存的产物（id + 标题 + 时间，最近的在前）。可选 query 按标题关键词过滤。","List saved artifacts (id + title + time, newest first). Optional query filters by title keyword."),
        parameters = schema(
            mapOf("query" to ("string" to L("标题关键词，可省略","Title keyword (optional)"))),
            emptyList(),
        ),
        handler = { args ->
            val items = artifacts.list(args.optString("query", ""), LIST_LIMIT)
            if (items.isEmpty()) {
                "还没有匹配的产物。"
            } else {
                val sb = StringBuilder()
                for (i in items) {
                    sb.append("- ").append(i.id).append(". ").append(i.title)
                        .append("（").append(i.kind).append("）\n")
                }
                sb.toString().trimEnd()
            }
        },
    )

    fun readArtifactTool(artifacts: com.pocketorca.bot.core.memo.ArtifactStore): ToolSpec = ToolSpec(
        name = "read_artifact",
        description = L("读取已保存产物的原文。id 来自 save_artifact/list_artifacts；长文会截断，可用 offset（字符偏移）续读。","Read the full text of a saved artifact. id comes from save_artifact/list_artifacts; long texts are truncated — use offset (char offset) to continue reading."),
        parameters = schema(
            mapOf(
                "id" to ("integer" to L("产物 id","Artifact id")),
                "offset" to ("integer" to L("可选：从第几个字符开始读，默认 0","Optional: char offset to start reading from, default 0")),
            ),
            listOf("id"),
        ),
        handler = { args ->
            val id = args.optString("id", "").trim().toLongOrNull()
                ?: args.opt("id")?.let { (it as? Number)?.toLong() }
                ?: throw ToolFailure("请提供 id 参数（产物编号）。")
            val offset = (args.opt("offset") as? Number)?.toInt()
                ?: args.optString("offset", "").trim().toIntOrNull() ?: 0
            val item = artifacts.byId(id) ?: throw ToolFailure("没有 id=$id 的产物。")
            val out = artifacts.readFull(item)
            when (out.status) {
                ReadStatus.MISSING -> throw ToolFailure("产物 " + id + " 的原文文件缺失。")
                ReadStatus.ERROR -> throw ToolFailure("产物 " + id + " 的原文读取失败。")
                ReadStatus.OK -> {
                    val text = out.text
                    val from = if (offset < 0) 0 else offset
                    val body = if (from >= text.length) {
                        "已到末尾（全文 " + text.length + " 字）。"
                    } else {
                        val end = minOf(text.length, from + com.pocketorca.bot.core.memo.ArtifactStore.MAX_READ_CHARS)
                        val part = text.substring(from, end)
                        if (end < text.length) {
                            part + "\n（已截断：全文 " + text.length + " 字，当前 offset=" + from +
                                "；继续读请调用 read_artifact(id=" + id + ", offset=" + end + ")）"
                        } else {
                            part
                        }
                    }
                    // M3：原文里若引用别的产物（artifact:<id>）→ 附「可 read_artifact」提示
                    val sb = StringBuilder(body)
                    for (ref in artifactRefs(text, excludeId = id)) {
                        sb.append('\n').append(artifactHintLine(ref, artifacts))
                    }
                    sb.toString()
                }
            }
        },
    )

    /** P2-4：同一句话在 5 分钟窗内重复出现（回填/重发造成）只留一条；不动库，只在检索侧去重。 */
    private const val DEDUPE_WINDOW_MS = 5 * 60 * 1000L

    private fun dedupeByContent(hits: List<ChatStore.MsgHit>): List<ChatStore.MsgHit> {
        val out = ArrayList<ChatStore.MsgHit>(hits.size)
        for (h in hits) {
            val dup = out.any { it.content == h.content && kotlin.math.abs(it.ts - h.ts) <= DEDUPE_WINDOW_MS }
            if (!dup) out.add(h)
        }
        return out
    }

    /* ------------------------- M3：read_chat（邻域原文） ------------------------- */

    private val ARTIFACT_PTR = Regex("artifact:(\\d+)")

    /** 文本里出现的 artifact:<id> 指针 → 去重后的 id 列表（排除 excludeId）。 */
    internal fun artifactRefs(text: String?, excludeId: Long = -1L): List<Long> {
        val out = ArrayList<Long>()
        if (text == null) return out
        for (m in ARTIFACT_PTR.findAll(text)) {
            val id = m.groupValues[1].toLongOrNull() ?: continue
            if (id != excludeId && id !in out) out.add(id)
        }
        return out
    }

    /** 产物联动提示行：该轮/该产物含 artifact 指针 → 附「可 read_artifact」。 */
    internal fun artifactHintLine(id: Long, artifacts: com.pocketorca.bot.core.memo.ArtifactStore?): String {
        val title = try {
            artifacts?.byId(id)?.title ?: ""
        } catch (_: Throwable) {
            ""
        }
        return if (title.isEmpty()) {
            "（另有产物 artifact:" + id + "，可 read_artifact(id=" + id + ")）"
        } else {
            "（该轮有产物「" + title + "」（artifact:" + id + "），可 read_artifact(id=" + id + ")）"
        }
    }

    fun readChatTool(
        chat: ChatStore?,
        artifacts: com.pocketorca.bot.core.memo.ArtifactStore?,
        tz: TimeZone = TimeZone.currentSystemDefault(),
    ): ToolSpec = ToolSpec(
        name = "read_chat",
        description = L("读取某条历史消息附近的完整原文。cid/msg_id 来自 recall_chat 的指针 chat/<cid>#<msg_id>；around 是前后各取几条（默认 4，最多 12）。","Read the full text around a past message. cid/msg_id come from the recall_chat pointer chat/<cid>#<msg_id>; around = how many messages before/after (default 4, max 12)."),
        parameters = schema(
            mapOf(
                "cid" to ("string" to L("会话 id（指针 # 前那段），留空=main","Conversation id (part before # in the pointer); empty = main")),
                "msg_id" to ("integer" to L("消息 id（指针 # 后数字）","Message id (number after # in the pointer)")),
                "around" to ("integer" to L("前后各取几条，默认 4，最多 12","Messages to take before/after, default 4, max 12")),
            ),
            listOf("msg_id"),
        ),
        handler = { args ->
            val id = (args.opt("msg_id") as? Number)?.toLong()
                ?: args.optString("msg_id", "").trim().toLongOrNull()
                ?: throw ToolFailure("请提供 msg_id 参数（recall_chat 指针里 # 后面的数字）。")
            val cid = args.optString("cid", "").trim()
            val around = ((args.opt("around") as? Number)?.toInt()
                ?: args.optString("around", "").trim().toIntOrNull() ?: 4).coerceIn(0, 12)
            if (chat == null) {
                "聊天记录不可用（数据库未就绪）。"
            } else {
                val anchor = chat.hitById(id)
                if (anchor == null) {
                    throw ToolFailure("没有 id=$id 的历史消息。")
                } else if (cid.isNotEmpty() && cid != anchor.cid) {
                    throw ToolFailure("消息 $id 在会话 chat/${anchor.cid} 里，不在 chat/$cid。")
                } else {
                    val turns = chat.neighborhood(anchor.cid, id, around, around)
                    val sb = StringBuilder()
                    for (t in turns) {
                        val who = if (t.role == "user") "用户" else "助手"
                        sb.append(if (t.id == id) "▶ " else "- ").append("[")
                            .append(shortTime(t.ts, tz)).append("] chat/").append(anchor.cid).append('#')
                            .append(t.id).append(' ').append(who).append("：").append(t.content).append('\n')
                    }
                    val (body, clipped) = com.pocketorca.bot.core.agent.ContextBudget.clipToTokens(
                        sb.toString().trimEnd(),
                        com.pocketorca.bot.core.agent.ContextBudget.TOOL_TEXT_TOKENS,
                    )
                    val out = StringBuilder(body)
                    if (clipped) {
                        out.append("\n（已截断：超出上下文预算 ")
                            .append(com.pocketorca.bot.core.agent.ContextBudget.TOOL_TEXT_TOKENS)
                            .append(" tok；可减小 around 或改用更近的 msg_id）")
                    }
                    // 原文与产物联动：窗口内出现 artifact:<id> → 附提示
                    for (t in turns) {
                        for (aid in artifactRefs(t.content)) {
                            out.append('\n').append(artifactHintLine(aid, artifacts))
                        }
                    }
                    out.toString()
                }
            }
        },
    )
}
