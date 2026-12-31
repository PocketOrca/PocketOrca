package com.pocketorca.bot.net

import android.content.Context
import com.pocketorca.bot.core.AppLog
import com.pocketorca.bot.core.ApiUrl
import com.pocketorca.bot.core.ChatEvent
import com.pocketorca.bot.core.ChatMessage
import com.pocketorca.bot.core.ChatService
import com.pocketorca.bot.core.MemoryAdmin
import com.pocketorca.bot.core.MemoryExport
import com.pocketorca.bot.core.MemoryFact
import com.pocketorca.bot.core.MemoryProposal
import com.pocketorca.bot.core.MemorySnapshot
import com.pocketorca.bot.core.Role
import com.pocketorca.bot.core.Settings
import com.pocketorca.bot.core.agent.AgentApi
import com.pocketorca.bot.core.agent.KtorLlmPort
import com.pocketorca.bot.core.db.AndroidSqliteDb
import com.pocketorca.bot.core.json.JArr
import com.pocketorca.bot.core.json.JObj
import com.pocketorca.bot.core.json.parseJson
import com.pocketorca.bot.core.memo.ChatStore
import com.pocketorca.bot.core.memo.FactExtractor
import com.pocketorca.bot.core.memo.MemoPort
import com.pocketorca.bot.core.memo.MemoStore
import com.pocketorca.bot.core.memo.RecentChat
import com.pocketorca.bot.core.memo.WriteIntent
import com.pocketorca.bot.core.port.AndroidMemoFiles
import com.pocketorca.bot.core.port.PrefsFlagStore
import com.pocketorca.bot.core.tools.BuiltinTools
import com.pocketorca.bot.core.tools.ToolRegistry
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.withContext
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.launch
import java.io.IOException

/**
 * BC-5：把 agent loop（core AgentApi）接到 ChatService 抽象。
 *
 * 与 [KtorChatService] 的差别只有一处：请求体带 `tools`，走工具循环；
 * 正文增量、工具活动行通过 [ChatEvent] 分流（工具行只做状态展示，不混进正文）。
 *
 * 记忆：注入走 [MemoPort]（事实层/原文层，会话级冻结块）；会话消息通过 [record]
 * 写入 bot 自有 chat.db（原文层），供 recall_chat 跨会话检索。
 */
class AgentChatService(
    context: Context,
    private val log: (String, String) -> Unit = { tag, msg -> AppLog.mark("$tag: $msg") },
) : ChatService, MemoryAdmin {

    private val appContext: Context = context.applicationContext
    private val io = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val db = AndroidSqliteDb.open(appContext)
    private val files = AndroidMemoFiles(appContext)
    private val memoStore = MemoStore(
        files,
        PrefsFlagStore(appContext.getSharedPreferences("pocketorca.memo", Context.MODE_PRIVATE)),
        db,
    )
    private val chatStore = ChatStore(db)

    /** M2：产物层（内容寻址原文 + artifact 表）。cid 取当前会话（newSession/stream 更新）。 */
    @Volatile
    private var currentCid: String = "main"
    private val artifactStore = com.pocketorca.bot.core.memo.ArtifactStore(
        db,
        com.pocketorca.bot.core.port.AndroidArtifactFiles(appContext),
        memoStore.facts(),
        cid = { currentCid },
    )

    /** L4 自定义搜索端点：stream() 里随 settings 刷新（单一来源，AgentChatService 不另存 prefs）。 */
    @Volatile
    private var webEndpoint: com.pocketorca.bot.core.web.engines.EndpointConfig? = null

    /**
     * W2 四层注册表：Bing → 百度移动 UA → DDG → 自定义端点（配置了才参与）。
     * 旧 FallbackSearch(Bing→Wiki) 下线（Wiki 动态探测挂账，W2 按任务书四层）。
     */
    private val webSearchPort = com.pocketorca.bot.core.web.engines.SearchRegistry(
        listOf(
            // vc48(1215)：Bing 降为第二层——1215 实测 cn.bing.com 中文分词崩坏，
            // 「本泽马 现状」等实体+属性查询返回单字「本」字典页（引号无效），且返回
            // 垃圾结果不抛错、failover 永不触发；Baidu 移动 UA 同查询实测命中相关新闻。
            com.pocketorca.bot.core.web.engines.SearchRegistry.Layer(
                "baidu",
                com.pocketorca.bot.core.web.engines.BaiduEngine(client),
            ),
            // vc53(1215)：新增搜狗移动层——m.sogou.com 免 key 直连实测可用（1213 判死的是
            // 桌面端 302 反爬墙，移动端数据岛 JSON 干净可解析且自带发布日期）；中英品牌名
            // 不一致（海康↔Hikvision）实测能接上，补 vc51 硬校验已知误杀盲区；与百度是
            // 不同上游索引（腾讯系），failover 才有真冗余。
            com.pocketorca.bot.core.web.engines.SearchRegistry.Layer(
                "sogou",
                com.pocketorca.bot.core.web.engines.SogouEngine(client),
            ),
            com.pocketorca.bot.core.web.engines.SearchRegistry.Layer(
                "bing",
                com.pocketorca.bot.core.web.engines.BingEngine(client),
            ),
            com.pocketorca.bot.core.web.engines.SearchRegistry.Layer(
                "ddg",
                com.pocketorca.bot.core.web.engines.DdgEngine(client),
            ),
            com.pocketorca.bot.core.web.engines.SearchRegistry.Layer(
                "custom",
                com.pocketorca.bot.core.web.engines.GenericEndpointEngine(client) { webEndpoint },
            ),
        ),
    )

    private val registry = ToolRegistry(
        BuiltinTools.all(
            files = files,
            facts = memoStore.facts(),
            chat = chatStore,
            artifacts = artifactStore,
        ) + com.pocketorca.bot.core.web.WebSearchTool.spec(
            search = webSearchPort,
            fetch = com.pocketorca.bot.core.web.KtorPageFetcher(client),
            diag = { d("web: $it") },
        ) + com.pocketorca.bot.core.web.WebResearchTool.spec(
            search = webSearchPort,
            fetch = com.pocketorca.bot.core.web.KtorPageFetcher(client),
            diag = { d("web: $it") },
            // vc54：TIME 意图子查询走 baidu×sogou 并行竞速（先过相关性校验者赢，另一路取消）
            timeSearch = com.pocketorca.bot.core.web.engines.RaceSearch(
                com.pocketorca.bot.core.web.engines.BaiduEngine(client),
                com.pocketorca.bot.core.web.engines.SogouEngine(client),
                diag = { d("web: $it") },
            ),
        ) + com.pocketorca.bot.core.web.OpenUrlTool.spec(
            fetch = com.pocketorca.bot.core.web.KtorPageFetcher(client),
            diag = { d("web: $it") },
        ),
    )

    /** 真机诊断日志（files/diag.log）：工具调用参数/结果、请求状态。仅追加，超 200KB 截留尾部。 */
    private val diagFile = java.io.File(appContext.filesDir, "diag.log")

    private fun d(line: String) {
        try {
            val s = "${System.currentTimeMillis()} $line\n"
            diagFile.appendText(s)
            if (diagFile.length() > 200_000) {
                diagFile.writeText(diagFile.readText().takeLast(60_000))
            }
        } catch (_: Throwable) {
        }
    }

    private inner class LoggedTools(private val inner: com.pocketorca.bot.core.agent.ToolPort) :
        com.pocketorca.bot.core.agent.ToolPort {
        override suspend fun call(name: String, argsJson: String): String {
            val out = try {
                inner.call(name, argsJson)
            } catch (t: Throwable) {
                d("tool $name THROW ${t.message}")
                throw t
            }
            val shownArgs = if (name == com.pocketorca.bot.core.web.WebSearchTool.NAME) argsJson.take(60) else argsJson.take(200)
            d("tool $name args=$shownArgs -> ${out.take(240)}")
            // UI 批次 2 §3：模型自己发起 web_research（技能路径/循环路径）也捕获来源表；
            // 失败结果不进映射（isToolFailure=真失败，无来源可挂）。
            if (name == com.pocketorca.bot.core.web.WebResearchTool.NAME) {
                val hook = webResultHook
                if (hook != null && !com.pocketorca.bot.core.agent.AgentLoop.isToolFailure(out)) {
                    try {
                        hook(out)
                    } catch (t: Throwable) {
                        d("web-result hook THROW ${t.message}")
                    }
                }
            }
            return out
        }
    }

    /** 循环路径 web_research 成功结果钩子（stream() 内设置，awaitClose 清空；null=无监听）。 */
    @Volatile
    private var webResultHook: ((String) -> Unit)? = null

    private val llm = KtorLlmPort(client) { tag, msg -> log(tag, msg) }
    private val memoPort = MemoPort(memoStore, relevanceGate = true)
    private val api = AgentApi(llm, LoggedTools(registry), memoPort)

    /** 记忆开关 prefs（与 MemoStore/PrefsFlagStore 同一个文件）。 */
    private val memoPrefs = appContext.getSharedPreferences("pocketorca.memo", Context.MODE_PRIVATE)

    /** 最近一次请求的端点/密钥：抽取跟主对话走同一 BYOK 配置。 */
    @Volatile
    private var lastBase: String? = null

    @Volatile
    private var lastBearer: String? = null

    /** 最近一次请求的模型名：抽取必须与主对话同模型，否则在线端 400（vc246）。 */
    @Volatile
    private var lastModel: String? = null

    /** 对话结束后的事实抽取（异步、非阻断；memoExtract 开关控制）。 */
    private val extractor = FactExtractor(
        memoStore, client,
        baseUrl = { lastBase },
        bearer = { lastBearer },
        model = { lastModel },
    )

    init {
        d("init tools=${registry.names()} body=${registry.toolsJson().toString().take(160)}")
        // vc74：自动抽取默认关（1222 用户拍板）——S25 实测每轮白烧 389-685ms 且恒 0 产出。
        // 旧版首启种 memoExtract=true 的逻辑删除；已装设备的旧 true 由用户在记忆页自行关。
    }

    /** 原文层同步：把一条会话消息写进 chat.db（幂等：同 cid/role/content/ts 只落一行）。 */
    fun record(cid: String, role: String, text: String) {
        if (text.isBlank()) return
        try {
            chatStore.append(cid, role, text, System.currentTimeMillis())
        } catch (t: Throwable) {
            log("chatdb", "append failed: " + (t.message ?: t::class.simpleName))
        }
    }

    fun memo(): MemoPort = memoPort

    /**
     * BC-6 旧会话回填：把 prefs 历史一次性导入 chat.db 原文层（recall_chat 才能搜到升级前的对话）。
     * 幂等双保险：prefs 标记防重入 + ChatStore.append 按 (cid,role,content,ts) 去重。
     */
    fun backfillConversations(convs: List<com.pocketorca.bot.core.Conversation>) {
        try {
            val prefs = appContext.getSharedPreferences("pocketorca.chatdb", Context.MODE_PRIVATE)
            if (prefs.getBoolean("backfilled.v1", false)) return
            val turns = com.pocketorca.bot.core.Backfill.turns(convs)
            var added = 0
            var skipped = 0
            for (t in turns) {
                // vc21：按 (cid,role,content) 去重（不看 ts）——已在运行时 record 落过的不要再导一遍
                if (chatStore.existsMsg(t.cid, t.role, t.text)) {
                    skipped++
                    continue
                }
                val id = chatStore.append(t.cid, t.role, t.text, t.ts)
                if (id > 0) added++
            }
            prefs.edit().putBoolean("backfilled.v1", true).apply()
            d("backfill convs=${convs.size} rows=${turns.size} added=$added skipped=$skipped")
        } catch (t: Throwable) {
            // 回填失败不阻断启动；下次启动重试（append 幂等，不会重复）
            d("backfill FAILED ${t.message}")
        }
    }

    /** 新会话时提升记忆段（原文层分段边界）+ 清该会话的注入冻结（P0-2：按 cid，不是全局清）。 */
    fun newSession(cid: String? = null) {
        if (!cid.isNullOrEmpty()) currentCid = cid
        try {
            memoStore.bumpSession()
        } catch (_: Throwable) {
        }
        io.launch {
            try {
                memoPort.dropFrozen(cid)
            } catch (_: Throwable) {
            }
        }
    }

    override suspend fun listModels(baseUrl: String, apiKey: String): List<String> =
        KtorChatService(client).listModels(baseUrl, apiKey)

    override suspend fun modelWindow(baseUrl: String, apiKey: String, model: String): Int =
        KtorChatService(client).modelWindow(baseUrl, apiKey, model)

    override fun stream(history: List<ChatMessage>, settings: Settings, sessionId: String?): Flow<ChatEvent> = callbackFlow {
        if (!sessionId.isNullOrEmpty()) currentCid = sessionId
        val url = ApiUrl.chatCompletions(settings.baseUrl)
        if (url.isEmpty()) {
            close(IOException("未配置 base_url"))
            return@callbackFlow
        }
        val msgs = JArr()
        // vc82 语言镜像：英文输入 → 双向 wrapper 只挂请求体本轮 user 消息（不落库不进历史；
        // 1224 实测 prompt 路由对 4B 无效，代码层判定是唯一有效杠杆）。中文零改动。
        val mirrored = com.pocketorca.bot.core.agent.ReplyLang.applyToMessages(
            history.map { (if (it.role == Role.USER) "user" else "assistant") to it.text },
        )
        if (history.isNotEmpty()) {
            d("reply-lang wrapped=${mirrored != history.map { (if (it.role == Role.USER) "user" else "assistant") to it.text }}")
        }
        for ((role, content) in mirrored) {
            msgs.put(JObj().put("role", role).put("content", content))
        }
        val lastUser = history.lastOrNull { it.role == Role.USER }?.text ?: ""
        // 上下文窗口：0 = 自动（以模型自己给出的窗口为准）；解析不到具体值就传 0 → 不裁剪。
        val ctxTokens = if (settings.contextWindow > 0) settings.contextWindow else try {
            KtorChatService(client).modelWindow(settings.baseUrl, settings.apiKey, settings.model)
        } catch (t: Throwable) {
            d("ctx resolve THROW ${t.message ?: t::class.simpleName}")
            0
        }
        lastBase = settings.baseUrl
        lastBearer = settings.apiKey
        lastModel = settings.model
        // E-5：设置页「联网搜索」关闭时，web_search 不注册给模型，技能层自动剥步骤（即时生效）。
        // W2：web_research / open_url 与 web_search 同开关同生命周期。
        registry.setDisabled(com.pocketorca.bot.core.web.WebSearchTool.NAME, !settings.webSearch)
        registry.setDisabled(com.pocketorca.bot.core.web.WebResearchTool.NAME, !settings.webSearch)
        registry.setDisabled(com.pocketorca.bot.core.web.OpenUrlTool.NAME, !settings.webSearch)
        // W2 L4：自定义搜索端点随 settings 刷新（空 = 不参与 failover）
        val ep = settings.searchEndpoint.trim()
        webEndpoint = if (ep.isEmpty()) null else com.pocketorca.bot.core.web.engines.EndpointConfig(
            ep,
            settings.searchEndpointKey.trim().ifEmpty { null },
        )

        // ⓪a P0-1 时间问题：「今天几号/现在几点」这类纯确定性事实直接由 now 工具答，不进模型。
        //     实测事故（vc24 首测）：模型没调 now、把星期日答成星期一。
        if (com.pocketorca.bot.core.memo.ActionIntent.isTimeQuestion(lastUser)) {
            val out = try {
                registry.call("now", "{}")
            } catch (t: Throwable) {
                "读取时间失败：" + (t.message ?: t::class.simpleName)
            }
            d("time-intent -> ${out.take(120)}")
            trySend(ChatEvent.Delta(out))
            close()
            return@callbackFlow
        }

        // ⓪a2 v0.1.1 #1 到期便签查询：「到期/过期」+ 便签名词 → 查 until<=今天，零模型。
        //   必须排在 isNoteRead 之前：「看看过期便签」同时命中读取闸，到期查询口径更窄优先。
        if (com.pocketorca.bot.core.memo.ActionIntent.isDueNotes(lastUser)) {
            val rows = try {
                memoStore.facts().dueNotes(8)
            } catch (t: Throwable) {
                d("due-notes THROW ${t.message ?: t::class.simpleName}")
                emptyList()
            }
            val reply = if (rows.isEmpty()) {
                "目前没有到期的便签。"
            } else {
                val sb = StringBuilder("⏰ 到期便签（").append(rows.size).append(" 条）：\n")
                for (r in rows) {
                    val untilTxt = com.pocketorca.bot.core.memo.Norm.mmdd(r.until - 86_400_000L)
                    sb.append("- ").append(r.value ?: "").append(if (untilTxt.isEmpty()) "" else "（至 $untilTxt）").append('\n')
                }
                sb.toString().trimEnd('\n')
            }
            d("due-notes rows=${rows.size}")
            trySend(ChatEvent.Delta(reply))
            close()
            return@callbackFlow
        }

        // ⓪a3 v0.1.1 #3 记忆盘点：「你都知道我什么」→ 列事实层全部生效条目，确定性直答。
        //   信任卖点：答案来自库不是模型，编不了。排除 episode（聊天残句不算「记住的事」）。
        if (com.pocketorca.bot.core.memo.ActionIntent.isMemoryInventory(lastUser)) {
            val reply = try {
                val rows = memoStore.facts().activeRows()
                    .filter { it.kind != "episode" }
                    .take(40)
                if (rows.isEmpty()) {
                    "我还没有记住你的任何信息。你可以说「帮我记住：…」，我会一直记得。"
                } else {
                    val lines = rows.joinToString("\n") { com.pocketorca.bot.core.memo.FactLogic.line(it) }
                    val lj = runCatching { memoStore.listJson() }.getOrDefault(JObj())
                    val prop = lj.optJSONArray("proposals")?.length() ?: 0
                    val head = "我记住了 ${rows.size} 条："
                    val tail = if (prop > 0) "\n（另有 $prop 条待确认候选，可在记忆页查看。）" else ""
                    head + "\n" + lines + tail
                }
            } catch (t: Throwable) {
                d("inventory THROW ${t.message ?: t::class.simpleName}")
                "读取记忆失败：" + (t.message ?: t::class.simpleName)
            }
            d("inventory -> ${reply.take(120)}")
            trySend(ChatEvent.Delta(reply))
            close()
            return@callbackFlow
        }

        // ⓪a4 v0.1.1 #2 单位换算：「5公斤等于多少斤」→ 换算表确定性直答（不进模型）。
        //   排在 calc 注入块之前：换算句含「等于多少」线索，calc 抽不出算式但语义必须按换算走。
        val unitHit = com.pocketorca.bot.core.memo.ActionIntent.unit(lastUser)
        if (unitHit != null) {
            d("unit-intent ${unitHit.value} ${unitHit.from} -> ${unitHit.result} ${unitHit.to}")
            trySend(ChatEvent.Delta(unitHit.reply))
            close()
            return@callbackFlow
        }

        // ⓪ vc60 便签读取：提到「便签」+ 查看/列出类说法 → 确定性调 note(list) 直接回清单。
        //   真机实据：「便签里都记了什么？」4B 零工具调用、16s，把 [备忘] 事实当便签列出还漏了真便签。
        if (com.pocketorca.bot.core.memo.ActionIntent.isNoteRead(lastUser)) {
            val out = try {
                registry.call("note", JObj().put("action", "list").toString())
            } catch (t: Throwable) {
                "读取便签失败：" + (t.message ?: t::class.simpleName)
            }
            d("note-read -> ${out.take(160)}")
            trySend(ChatEvent.Delta(out))
            close()
            return@callbackFlow
        }

        // ⓪a2 vc61 产物列表：「我保存过哪些文章」→ 确定性调 list_artifacts（真机 4B 零工具调用、答出旧列表漏新件）
        if (com.pocketorca.bot.core.memo.ActionIntent.isArtifactList(lastUser)) {
            val out = try {
                registry.call("list_artifacts", "{}")
            } catch (t: Throwable) {
                "读取产物列表失败：" + (t.message ?: t::class.simpleName)
            }
            d("artifact-list -> ${out.take(160)}")
            trySend(ChatEvent.Delta(out))
            close()
            return@callbackFlow
        }

        // ⓪ P0-1 便签写入：说了「便签」→ 确定性写 便签.md 并直接确认（产物层，不进模型）。
        val noteHit = com.pocketorca.bot.core.memo.ActionIntent.note(lastUser)
        if (noteHit != null) {
            val out = try {
                registry.call("note", JObj().put("action", "add").put("text", noteHit.text).toString())
            } catch (t: Throwable) {
                "便签写入失败：" + (t.message ?: t::class.simpleName)
            }
            // vc90：同写入事实层 kind=note + until（v0.1.1 #1 到期查询的数据源；此前只写
            // 便签.md 产物层，dueNotes 查 facts 表永远空——真机 1231 实锤半接线）。
            if (!com.pocketorca.bot.core.agent.AgentLoop.isToolFailure(out)) {
                try {
                    val nowMs = System.currentTimeMillis()
                    memoStore.facts().put(
                        null, null, noteHit.text, null, "note", "user", "", 1.0, 0L, nowMs,
                        com.pocketorca.bot.core.memo.ActionIntent.noteUntilMs(noteHit.text, nowMs),
                    )
                    val until = com.pocketorca.bot.core.memo.ActionIntent.noteUntilMs(noteHit.text, nowMs)
                    d("due-note-sync until=$until")
                } catch (t: Throwable) {
                    d("due-note-sync THROW ${t.message ?: t::class.simpleName}")
                }
            }
            d("note-intent content=${noteHit.text} -> ${out.take(160)}")
            trySend(ChatEvent.Delta(if (com.pocketorca.bot.core.agent.AgentLoop.isToolFailure(out)) out else "已记到便签：${noteHit.text}"))
            close()
            return@callbackFlow
        }

        // ① vc23 写入全确定性：用户明确说「记住…」→ 系统直接写事实层 + 直接回一句确认，**不进模型**。
        //    依据：vc21 把确认真相交给 4B，实测回成「你说过：我的车是黑色途观，我对花生过敏。」（照抄历史块）；
        //    确认句是固定句式，没有需要模型发挥的地方，短路后零幻觉、零等待（原来 2–15s）。
        //    P1-5：提醒类不支持（固定文案）；「记住X，顺便问Y」只写 X，Y 交回模型回答。
        val preSatisfiedTools = LinkedHashSet<String>()
        val write = com.pocketorca.bot.core.memo.WriteIntent.parse(lastUser)
        if (write != null && write.unsupported) {
            d("write-intent unsupported: $lastUser")
            trySend(ChatEvent.Delta("我还不会设置提醒。你可以把要提醒的事记到便签里，我会记下来。"))
            close()
            return@callbackFlow
        }
        if (write != null && write.content.isNotEmpty()) {
            val out = try {
                registry.call("remember", JObj().put("content", write.content).toString())
            } catch (t: Throwable) {
                "写入失败：" + (t.message ?: t::class.simpleName)
            }
            d("write-intent content=${write.content} rest=${write.rest} -> ${out.take(160)}")
            val failed = com.pocketorca.bot.core.agent.AgentLoop.isToolFailure(out) || out.contains("写入失败")
            if (write.rest.isEmpty()) {
                // vc84（真机实锤）：回执须用工具产出 out（structured 时为「已记住：我 · 车 = 黑色途观」拆键形态）；
                // 旧码写死「已记住：${write.content}」→ 气泡与 diag 分叉，supersede/拆键成果不显示。
                val reply = if (failed) "没记住，写入出错了：$out" else out
                trySend(ChatEvent.Delta(reply))
                close()
                return@callbackFlow
            }
            // D1-T5：事实已写入（rest 非空继续交给模型）→ remember 对动作断言可见，
            // 模型回「已记住」不再被误判谎报补执行
            msgs.put(JObj().put("role", "user").put("content", "【系统注入·记忆写入】" + out))
            preSatisfiedTools.add("remember")
        }

        // ③ vc21 确定性检索前移：把与当前问题相关的其他会话原文塞进上下文（短省略问句不做全量注入）
        val block = try {
            // M3：问历史类问句先走 wantRaw 原文窗口（命中 top1 ±3 条 ≤250 tok）；不命中再回旧碎片块
            RecentChat.buildRawWindow(chatStore, lastUser, sessionId, nowMs = System.currentTimeMillis())
                ?: RecentChat.build(chatStore.all(), sessionId, query = lastUser, nowMs = System.currentTimeMillis())
        } catch (t: Throwable) {
            d("recent THROW ${t.message}")
            null
        }
        if (block != null) {
            msgs.put(JObj().put("role", "user").put("content", block))
            d("recent block chars=${block.length}")
        }

        // ④ 模块 D 技能层：命中内置 SKILL.md 则以独立 role=user 块注入（前缀【系统注入·技能】，
        //    Qwen 禁第二条 system；前缀同时让 MemoLogic.lastUserText 跳过它，不拿技能正文当查询）。
        //    P1-6：可同时注入 2 个技能；注册表没有 web_search 时剥掉联网步骤。
        val hasWeb = registry.isEnabled("web_search")
        // ⑥ vc56 联网确定性短路（四级裁决链第③级）：命中联网意图就不赌模型发起 tool call
        //    （1218 实锤：2B/4B 看 web_lookup 技能正文也不调 web_research → 无素材 → 编）。
        //    系统直接跑 web_research 管道，素材块注入后模型只做合成；检索失败如实收工不进模型。
        //    触发口径见 WebIntent：显式动词或时效词；「今天/现在」裸词不触发（防寒暄误联网）。
        //    vc66（1220 真机）：省略/指代句闸——只吃 lastUser 原文的短路会把「多少钱」当成独立
        //    意图（上文问华为旗舰手机，接一句「多少钱」→ 拿「多少钱」去搜）。有上一轮用户问题
        //    就按上下文回填主语（query(prevUser)），没有上文则不短路、交模型。
        val webHit0 = settings.webSearch && com.pocketorca.bot.core.web.WebIntent.hit(lastUser)
        val prevUser = history.filter { it.role == Role.USER }.dropLast(1).lastOrNull()?.text
        val ellipsis = com.pocketorca.bot.core.web.WebIntent.isEllipsis(lastUser)
        val webHit = webHit0 && !(ellipsis && prevUser.isNullOrBlank())
        val webQuery = if (webHit) com.pocketorca.bot.core.web.WebIntent.query(lastUser, prevUser) else ""
        if (webHit0) d("web-intent ellipsis=$ellipsis prev=${prevUser?.take(24)} q=$webQuery")
        var webShortCircuit = false
        if (webHit && webQuery.isNotEmpty()) {
            val out = try {
                registry.call(
                    com.pocketorca.bot.core.web.WebResearchTool.NAME,
                    JObj().put("query", webQuery).toString(),
                )
            } catch (t: Throwable) {
                d("web-shortcut THROW ${t.message ?: t::class.simpleName}")
                ""
            }
            val failed = out.isEmpty() || com.pocketorca.bot.core.agent.AgentLoop.isToolFailure(out)
            d("web-shortcut q=$webQuery chars=${out.length} failed=$failed")
            if (failed) {
                // 检索失败不进模型：进去它就会拿模型知识编。如实收工（宁可查不到不给垃圾，vc51 口径）。
                trySend(ChatEvent.Tool("⟡ 联网检索没成功"))
                trySend(ChatEvent.Delta("联网检索没成功（$out）。我先不猜，你可以换个说法再让我查。".trim()))
                close()
                return@callbackFlow
            }
            webShortCircuit = true
            // UI 批次 2 §3：来源表随素材块发出（确定性映射，编号只认这张表）
            val sources = com.pocketorca.bot.core.Citations.parse(out)
            if (sources.isNotEmpty()) trySend(ChatEvent.Sources(sources))
            // 素材块贴着问题注入（user 连续块可用，Qwen 禁第二条 system）；
            // 技能层的 web_lookup 不再注入（下面循环跳过），防模型再自己去调工具空转。
            msgs.put(
                JObj().put("role", "user").put(
                    "content",
                    "【系统注入·网络检索素材】以下是系统刚联网检索并交叉整理的素材：\n$out\n\n" +
                        "回答要求：只能使用上面素材块与记忆注入里的信息；素材里没有的就如实说「没查到」，绝对不要编。" +
                        "数字类信息以素材里带日期的来源为准，来源有分歧要明示。" +
                        "人物/归属类问题（谁担任/谁提出/哪一年）：只按素材回答，素材没写答案就说没查到，" +
                        "多来源说法不一致时必须明示「来源不一致」，不要自行取舍；素材标注「仅单一来源」时要如实转述这一限制。" +
                        "正文里引用素材的句子在句末标 [编号]（如 [1]，编号取素材块的 [正文 N]/[摘要 N] 的 N，不要编编号）。" +
                        "回答末尾另起一行写「来源：」并把实际用到的链接逐条附上。" +
                        "不要再调用任何联网工具。",
                ),
            )
            trySend(ChatEvent.Tool("⟡ 已自动联网检索（$webQuery）"))
        }
        val skills = com.pocketorca.bot.core.skills.Skills.matchAll(lastUser)
        for (s in skills) {
            // vc56：已确定性短路联网的轮次不再注入 web_lookup 技能正文（素材块已带回答合同）
            if (webShortCircuit && s.id == "web_lookup") continue
            msgs.put(JObj().put("role", "user").put("content", com.pocketorca.bot.core.skills.Skills.block(s, hasWeb)))
            d("skill matched=${s.id} web=$hasWeb")
        }

        // ⑤ P0-1 计算前移：提问里有能机械求值的算式 → 本地算出确定值前置给模型，
        //    并在终答处校验（AgentLoopRunner.auditFinal：模型没调 calc 时补正）。
        val calcHit = com.pocketorca.bot.core.memo.ActionIntent.calc(lastUser)
        if (calcHit != null) {
            msgs.put(
                JObj().put("role", "user").put(
                    "content",
                    "【系统注入·计算】${calcHit.expr} = ${calcHit.value}。回答这类算式必须使用这个本地计算结果，不要心算、不要给别的数值。",
                ),
            )
            d("calc-intent expr=${calcHit.expr} = ${calcHit.value}")
        }

        // ⓪c vc60 日期上下文：问日期/天数且句中有相对日期短语（「下周三去杭州还有几天」）→
        //    系统算好目标日+天数前置。实测 4B 会把 4 天答成 5 天（还乱调 calc expr=3）/「还有2天」。
        try {
            val dc = com.pocketorca.bot.core.memo.ActionIntent.dateContext(lastUser, System.currentTimeMillis())
            if (dc != null) {
                msgs.put(JObj().put("role", "user").put("content", dc))
                d("date-block -> ${dc.take(120)}")
            }
        } catch (t: Throwable) {
            d("date-block THROW ${t.message}")
        }

        // ⓪b 句中带时间提问（「…顺便告诉我今天几号」）→ 前置准确时间，防模型凭感觉编星期几
        if (com.pocketorca.bot.core.memo.ActionIntent.hasTimeAsk(lastUser)) {
            val out = try {
                registry.call("now", "{}")
            } catch (t: Throwable) {
                ""
            }
            if (out.isNotEmpty()) {
                msgs.put(JObj().put("role", "user").put("content", "【系统注入·当前时间】" + out + "（回答时间/日期必须用这条，不要猜。）"))
                d("time-block -> ${out.take(80)}")
            }
        }
        // vc67：已确定性检索并注入素材块的轮次，把 web 工具从本次 tools 列表摘掉。
        // 1220 真机实锤：素材块里写了「不要再调用任何联网工具」但 4B 仍调 web_search（query 还是
        // 无关旧词），其结果追加在素材块之后盖掉素材 → 回答串题。prompt 约束不可靠，改由工具表硬拦。
        val toolsArr = parseJson(
            registry.toolsJson(
                excluding = if (webShortCircuit) com.pocketorca.bot.core.agent.AgentLoop.WEB_RESULT_TOOLS else emptySet(),
            ).toString(),
        ) as JArr
        val body = JObj()
            .put("model", settings.model)
            .put("stream", true)
            .put("messages", msgs)
            .put("tools", toolsArr)
        log("agent", "POST $url model=${settings.model} msgs=${history.size} tools=${registry.names().size}")
        d("POST model=${settings.model} msgs=${history.size} url=$url")

        // 本轮正文累积：对话完成后交给 FactExtractor 抽取事实（陈述句落事实层的唯一通道）
        val replyAcc = StringBuilder()
        // vc56 查证审计：终答宣称「查到/来源」但本轮零联网证据（无短路、无工具行）→ 判编造，追加更正
        var webToolSeen = false
        val listener = object : AgentApi.Listener {
            override fun onChunk(text: String) {
                replyAcc.append(text)
                trySend(ChatEvent.Delta(text))
            }

            override fun onReasoning(text: String) {
                // 状态行由工具事件给出；思考内容不进正文（v0.1.0 不展示 reasoning）
            }

            override fun onTool(line: String) {
                if (line.contains("web_search") || line.contains("web_research") || line.contains("open_url")) {
                    webToolSeen = true
                }
                d("tool-line: ${line.take(160)}")
                trySend(ChatEvent.Tool(line))
            }

            override fun onDone(status: String, statsJson: String) {
                d("done status=$status stats=${statsJson.take(300)}")
                if (status != "200") {
                    val msg = errorOf(statsJson) ?: ("HTTP $status")
                    close(IOException(msg))
                } else if (errorOf(statsJson) != null) {
                    close(IOException(errorOf(statsJson)!!))
                } else {
                    // vc56 查证审计：「查到/来源」类宣称 + 本轮零联网证据 → 正文末尾追加更正（不删原答，
                    // 与 AssertionAudit「声明与实情冲突必须主动摊开」同纪律；「没查到/查不到」是诚实否定，不审计）
                    val claimReply = replyAcc.toString()
                    if (!webShortCircuit && !webToolSeen && fabricatesWebClaim(claimReply)) {
                        trySend(ChatEvent.Delta("\n（更正：本轮没有实际联网检索，以上内容未经查证。）"))
                    }
                    close()
                    // 本轮成功：后台抽取（非阻断；开关 memo.extract 关则不发请求）
                    val reply = replyAcc.toString()
                    if (lastUser.length >= 4 && reply.isNotEmpty()) {
                        io.launch {
                            try {
                                d(extractor.run(lastUser, reply).summary())
                            } catch (t: Throwable) {
                                d("extract THROW " + (t.message ?: t::class.simpleName))
                            }
                        }
                    }
                }
            }
        }

        // vc60：write_article 兜底落盘——4B 实测 2/2 只输出正文、一次 save_artifact 都不调，
        // 正文就丢了。技能命中时给 AgentApi 一个落盘回调：模型宣称"已保存"没调工具 / 正文写完
        // 没调工具（非中断）两种场景都由系统把正文存成产物并补「已保存：…」回执。
        val articleFallback: (suspend (String) -> String?)? =
            if (skills.any { it.id == "write_article" }) { content ->
                try {
                    val body = articleBody(content)
                    val refusal = listOf(
                        "i don't have access", "i cannot", "i can't", "cannot save",
                        "无法保存", "没法保存", "不能保存", "抱歉",
                    )
                    if (body.length < 80) {
                        // 只有一句回执/没有正文：不把回执本身当产物存（宁可如实说没保存）
                        d("auto-save skip: body too short (${body.length})")
                        null
                    } else if (refusal.any { it in body.take(200).lowercase() }) {
                        // vc62：模型拒答/道歉（「I don't have access to save artifacts…」）不是文章，不落盘
                        d("auto-save skip: refusal")
                        null
                    } else {
                        val title = articleTitle(body, lastUser)
                        val kind = if (lastUser.contains("翻译")) "translation" else "article"
                        val out = registry.call(
                            "save_artifact",
                            JObj().put("title", title).put("kind", kind).put("content", body).toString(),
                        )
                        d("auto-save artifact title=$title -> ${out.take(120)}")
                        if (com.pocketorca.bot.core.agent.AgentLoop.isToolFailure(out)) null else out
                    }
                } catch (t: Throwable) {
                    d("auto-save THROW " + (t.message ?: t::class.simpleName))
                    null
                }
            } else null
        val req = AgentApi.Request(
            url, body.toString(), settings.apiKey, tools = true,
            calcHit = calcHit, ctxTokens = ctxTokens,
            scopeKey = sessionId ?: "main",
            preSatisfied = preSatisfiedTools,
            articleFallback = articleFallback,
        )
        // UI 批次 2 §3：循环路径 web_research 来源表捕获（短路路径已在上面直接发过）
        webResultHook = { out ->
            val sources = com.pocketorca.bot.core.Citations.parse(out)
            if (sources.isNotEmpty()) trySend(ChatEvent.Sources(sources))
        }
        val session = api.start(io, req, listener)
        log("agent", "session=${session.id} started")
        awaitClose {
            webResultHook = null
            api.abort(session)
            log("agent", "session=${session.id} closed")
        }
    }

    /* ---------------- MemoryAdmin（记忆页：只读视图 + 开关 + 导出/清空） ---------------- */

    override suspend fun snapshot(): MemorySnapshot = withContext(Dispatchers.IO) {
        val lj = runCatching { memoStore.listJson() }.getOrElse { JObj() }
        val entries = mutableListOf<String>()
        lj.optJSONArray("entries")?.let { a ->
            for (i in 0 until a.length()) a.optJSONObject(i)?.let { entries.add(it.optString("text")) }
        }
        val proposals = mutableListOf<MemoryProposal>()
        lj.optJSONArray("proposals")?.let { a ->
            for (i in 0 until a.length()) a.optJSONObject(i)?.let {
                proposals.add(MemoryProposal(it.optInt("i", i), it.optString("text")))
            }
        }
        val factRows = mutableListOf<MemoryFact>()
        runCatching {
            for (r in memoStore.facts().activeRows().take(200)) {
                factRows.add(MemoryFact(id = r.id, text = com.pocketorca.bot.core.memo.FactLogic.line(r)))
            }
        }
        val recent = mutableListOf<String>()
        runCatching {
            // 原文层跨会话：会话 cid 不等于 main，取全库最后 8 条
            for (t in chatStore.all().takeLast(8)) {
                val who = if (t.role == "user") "我" else "助手"
                recent.add(who + "：" + t.content.replace("\n", " ").take(60))
            }
        }
        MemorySnapshot(
            injectOn = memoStore.injectOn(),
            writeOn = memoStore.writeOn(),
            extractOn = memoStore.extractOn(),
            factsOn = memoStore.factsOn(),
            facts = factRows,
            entries = entries,
            proposals = proposals,
            chatCount = runCatching { chatStore.count() }.getOrDefault(0L),
            recent = recent,
            lastError = memoStore.lastError().ifEmpty { if (lj.has("error")) lj.optString("error") else "" },
        )
    }

    override suspend fun setSwitch(key: String, on: Boolean) = withContext(Dispatchers.IO) {
        val prefKey = when (key) {
            "inject" -> "memoInject"
            "facts" -> "memoFacts"
            "write" -> "memoWrite"
            "extract" -> "memoExtract"
            else -> key
        }
        memoStore.setSwitch(prefKey, on)
        d("switch $prefKey=$on")
        if (prefKey == "memoInject" || prefKey == "memoFacts") memoPort.requestRefresh()
    }

    override suspend fun acceptProposal(index: Int): String = withContext(Dispatchers.IO) {
        if (memoStore.acceptProposal(index)) {
            memoPort.requestRefresh()
            "已采纳"
        } else {
            "采纳失败：" + memoStore.lastError().ifEmpty { "索引无效" }
        }
    }

    override suspend fun ignoreProposal(index: Int): String = withContext(Dispatchers.IO) {
        if (memoStore.ignoreProposal(index)) "已忽略" else "忽略失败：" + memoStore.lastError().ifEmpty { "索引无效" }
    }

    override suspend fun export(): MemoryExport = withContext(Dispatchers.IO) {
        val o = JObj()
        o.put("app", "PocketOrca-bot")
        o.put("exported_at", System.currentTimeMillis())
        val facts = JArr()
        runCatching {
            val arr = parseJson(memoStore.facts().rowsJson(500)) as JArr
            for (i in 0 until arr.length()) facts.put(arr.optString(i))
        }
        o.put("facts", facts)
        val entries = JArr()
        runCatching {
            val lj = memoStore.listJson()
            lj.optJSONArray("entries")?.let { a ->
                for (i in 0 until a.length()) entries.put(a.optJSONObject(i)?.optString("text") ?: "")
            }
        }
        o.put("entries", entries)
        val chats = JArr()
        runCatching {
            for (t in chatStore.all()) {
                chats.put(JObj().put("cid", t.cid).put("role", t.role).put("ts", t.ts).put("text", t.content))
            }
        }
        o.put("chats", chats)
        val text = o.toString()
        var path = ""
        runCatching {
            val dir = java.io.File(appContext.filesDir, "export")
            if (!dir.exists()) dir.mkdirs()
            val f = java.io.File(dir, "memory-" + System.currentTimeMillis() + ".json")
            f.writeText(text)
            path = f.absolutePath
        }
        d("export chars=${text.length} path=$path")
        MemoryExport(text = text, path = path)
    }

    override suspend fun clearFacts(): String = withContext(Dispatchers.IO) {
        val n = memoStore.facts().clearAll()
        memoStore.clearProposals()
        memoPort.requestRefresh()
        d("clear-facts n=$n")
        if (memoStore.facts().lastError().isNotEmpty()) "清空失败：" + memoStore.facts().lastError() else "已清空事实层（$n 条）"
    }

    override suspend fun deleteFact(id: String): String = withContext(Dispatchers.IO) {
        val fs = memoStore.facts()
        val ok = fs.tombstone(id)
        if (ok) {
            memoPort.requestRefresh()
            d("delete-fact id=$id")
            "已删除"
        } else {
            "删除失败：" + fs.lastError().ifEmpty { "条目不存在或已删除" }
        }
    }

    override suspend fun clearChats(): String = withContext(Dispatchers.IO) {
        val n = chatStore.clearAll()
        d("clear-chats n=$n")
        "已清空会话原文（$n 条）"
    }

    /* ---------------- S0 系统提示词（可编辑） ---------------- */

    override suspend fun systemPrompt(): String = withContext(Dispatchers.IO) {
        runCatching { memoStore.s0Text() }.getOrDefault("")
    }

    override suspend fun saveSystemPrompt(text: String): String = withContext(Dispatchers.IO) {
        val o = try {
            memoStore.fileSave(com.pocketorca.bot.core.port.MemoNames.SYSTEM, text, null)
        } catch (t: Throwable) {
            JObj().put("ok", false).put("error", t.message ?: t::class.simpleName ?: "保存异常")
        }
        val ok = o.optBoolean("ok", false)
        d("s0-save len=${text.length} ok=$ok")
        if (ok) {
            if (text.trim().isEmpty()) "已恢复内置默认提示词" else "已保存（${text.length} 字），下一轮对话生效"
        } else {
            "保存失败：" + o.optString("error", "未知错误")
        }
    }

    private fun errorOf(statsJson: String): String? = try {
        val o = parseJson(statsJson) as? JObj
        o?.optString("error", "")?.ifEmpty { null }
    } catch (_: Throwable) {
        null
    }

    /**
     * vc56 查证审计词表（App 层兜底网，触发词漏网问句的最后一道）：
     * 终答含「宣称查到」固定短语但本轮零联网证据 → 编造。口径收窄防误杀：
     * 「没查到/查不到/没搜到」是诚实否定不算；「来源」单独出现不算（列表文案），要连着「来源：」。
     */
    /** vc60：从模型回复里剥出可落盘的正文——去掉「已保存：…artifact:…」回执行、「（更正：…」行，
     *  以及正文前的寒暄行（「好的，请稍等…」——以标题行/首个正文段为起点）。 */
    private fun articleBody(reply: String): String {
        val keep = ArrayList<String>()
        for (ln in reply.lines()) {
            val s = ln.trim()
            if (s.startsWith("已保存") && s.contains("artifact:")) continue
            if (s.startsWith("（更正：")) continue
            keep.add(ln)
        }
        val trimmed = keep.dropWhile { it.isBlank() }
        // 若前 3 行里有「标题：/ # 标题」行且前面都是寒暄，从标题行开始算正文
        val titleIdx = trimmed.take(3).indexOfFirst { looksLikeTitle(it) }
        val body = if (titleIdx > 0) trimmed.drop(titleIdx) else trimmed
        return body.joinToString("\n").trim()
    }

    private fun looksLikeTitle(raw: String): Boolean {
        val s = raw.trim().replace("**", "").replace("__", "")
        if (s.isEmpty()) return false
        if (s.startsWith("#") && s.trimStart('#').trim().isNotEmpty()) return true
        return s.startsWith("标题：") || s.startsWith("标题:") || s.startsWith("题目：") || s.startsWith("题目:")
    }

    /** vc60：从写的正文里取产物标题——优先「标题：」行 / # 标题行（前 3 行内），否则首个非寒暄行；≤24 字。 */
    private fun articleTitle(reply: String, lastUser: String): String {
        val lines = reply.lines().map { it.trim() }.filter { it.isNotEmpty() }
        val chatty = arrayOf("好的", "请稍等", "以下是", "这是一篇", "下面", "我将", "现在为您", "这是关于", "为您", "当然")
        val head = lines.firstOrNull { looksLikeTitle(it) }
            ?: lines.firstOrNull { ln ->
                val c = ln.replace("**", "").trim()
                chatty.none { c.startsWith(it) } && !c.endsWith("：") && !c.endsWith(":")
            }
            ?: lines.firstOrNull()
        if (head != null) {
            var t = head.replace("**", "").replace("__", "").trimStart('#').trim()
            if (t.startsWith("标题")) t = t.removePrefix("标题").trimStart('：', ':', ' ')
            if (t.startsWith("题目")) t = t.removePrefix("题目").trimStart('：', ':', ' ')
            t = t.trim('*', '_', '「', '」', '“', '”', '《', '》', '"', ' ')
            t = t.trimEnd('。', '，', '.', '、', '：', ':')
            // vc62：首行是长句（4B 常把第一句当标题，如「杭州的秋天，仿佛是一幅…的水墨画」）→ 取第一个逗号前的短题
            if (t.length > 12 && ('，' in t || ',' in t)) {
                val head = t.substringBefore('，').substringBefore(',').trim()
                if (head.length >= 2) t = head
            }
            if (t.length >= 2) return if (t.length > 24) t.substring(0, 24) else t
        }
        val u = lastUser.trim()
        return if (u.length > 16) u.substring(0, 16) else u.ifEmpty { "未命名文章" }
    }

    private fun fabricatesWebClaim(text: String): Boolean {
        if (text.isEmpty()) return false
        // vc60：补「无法联网」类否定（关掉联网开关后模型已如实说没法联网，仍被追加"未经查证"更正）
        val negatives = arrayOf(
            "没查到", "查不到", "没搜到", "搜不到", "无法核实", "未经查证",
            "无法联网", "没法联网", "不能联网", "无法获取", "没法查", "不能查", "无法查询", "没联网",
        )
        if (negatives.any { it in text }) return false
        val claims = arrayOf("查到了", "根据搜索", "据新闻", "搜索结果显示", "据检索", "天气查询", "据天气预报", "根据最新天气")
        if (claims.any { it in text }) return true
        // vc60：「来源：」只有后面跟着真链接/来源编号才算联网宣称。
        // 旧逻辑裸判「来源：」→「来源：now 工具」「来源：无」都被误判成编造联网。
        return Regex("来源[：:][\\s\\S]{0,60}https?://").containsMatchIn(text) ||
            Regex("来源[：:][^\\n]*(\\[正文|\\[摘要|\\[\\d+\\])").containsMatchIn(text)
    }

    private companion object {
        val client: HttpClient by lazy {
            HttpClient(OkHttp) {
                expectSuccess = false
                install(HttpTimeout) {
                    connectTimeoutMillis = 15_000
                }
            }
        }
    }
}
