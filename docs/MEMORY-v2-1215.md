# MEMORY-v2-1215 · 记忆系统五层收口（执行记录）

> 任务书：`~/PocketOrca-bot-TASKBOOK-MEMORY-1215.md`（定义方 8T，执行方 VM）
> 基线：`ee7dc45`（vc44，505 绿）
> 范围：M1 DDL v3 → M2 artifact → M3 recall 指针/原文 → M4 write_article → M5 注入预算统一

## 0 五层定案（代码以此为准，写进 Ddl.kt 注释）

| 层 | 存储 | 时间语义 | 注入时机 |
|---|---|---|---|
| 事实层 fact | facts.kind ∈ fact/pref/habit/profile | 去时间化，只能 superseded 取代 | 每轮 memo 块（[常驻]/[相关记忆]） |
| 情景层 episode | facts.kind='episode' | 带时间戳，追加后不可改（永不 supersede） | 每轮 memo 块 [经历] 段（带日期） |
| 便签层 note | facts.kind='note' + until 列 | 可过期（until=0 不过期） | 每轮 memo 块 [备忘] 段，过期项不注入 |
| 内容层 content | msg 表原文 + artifact 表 | 不可变 | recall 按需回读 |
| 技能层 skills | Skills.kt | 流程合同 | 命中触发词注入 |

## 1 开工前裁定（对任务书四处矛盾的取舍，8T 未再审，用户授权统筹）

1. **「加三列」是笔误**：全仓只有任务书提 until/sensitivity，五层表也只描述这两列 → V3 只加 2 列。
2. **episode 索引必须改**：`uq_facts_live(ent,pred)` 原只排除 note，episode 落进去会被 IGNORE 吞或被 supersede，
   与「只增不改」冲突 → V3 改为 `kind<>'note' AND kind<>'episode'`，另建 `uq_facts_episode ON facts(ts,val) WHERE kind='episode'`
   （同刻同文去重、异刻可重）。`FactStore.put` 加 episode 分支＝纯 INSERT、ent/pred 空串、永不 supersede。
   连带 resident / stats.active 的 `kind<>'note'` 改为 `kind<>'note' AND kind<>'episode'`（pref/habit/profile 仍算事实层）。
3. **sensitivity**：工具层不暴露该参数、`put()` 不接该参（列默认 local-only）→ must-fail 用例改为断言工具 schema 里
   查不到 `sensitivity`/`cloud-ok`（模型不可能造 cloud-ok），而非空喊「不路由」。
4. **read_artifact 加可选 offset**（M2 落地）：M4 修改流程要先取原文，>1600 字无 offset 改不了。

## 2 M1 · DDL v3：kind=episode + until + sensitivity

改动文件：`Ddl.kt`（VERSION=3、V3 六条、migrate 按版本逐级 v1→v2→v3）、`Norm.kt`（timeWordIn/untilMs）、
`FactLogic.kt`（Row.until/sensitivity、[经历] 行渲染、plan 跳过 episode）、`FactStore.kt`（COLS 22 列、
put episode 分支、put(until=)、episodeRows()、renderMd/saveFromMd 排除 episode、resident/stats 排除 episode）、
`MemoLogic.kt`（build 加 episodes 参数 + [经历] 段）、`MemoStore.kt`（noteLines 过期过滤、episodeLines）、
`BuiltinTools.kt`（remember：until 参数 + kind 探测 fact/episode/note + 回执有效期说明）、`AndroidDb.kt`（日志文案）。

判定规则（remember）：显式/可认 pred → fact；否则句中带时间词（今天/明天/下周/周X/X月X日）→ episode；否则 → note。

**偏差/取舍**
- 任务书「note+until 过期后注入过滤」：过滤在 `MemoStore.noteLines()`（读数时按 now 判 `until>0 && now>until`），
  未用 SQL 过滤（`until` 列缺索引，行数 ≤4）。开关 `memo.expireFilter` 留到 M5。
- 情景行**不落 记忆.md**（`renderMd` / `saveFromMd` 的 current 均排除 episode），防 [经历] 行被回存成 note 或墓碑；
  情景层只存库 + 注入。与任务书「存储=facts 表」一致，落 md 属未要求的实现细节。
- E2eMemoryTest 原断言「我下周三去杭州出差 → [备忘]」按新行为改写为 [经历]（episodeLines）；测试总数只增不减。
- 新增 `MemoryV3Test.kt` 11 条：v3 建库/索引分流、v1→v3 迁移旧数据保留 + 默认值、V3 语句钉住、
  episode 追加/去重、remember kind 路由、until 解析（周五落周五 + 不可解析如实说明）、过期便签过滤、
  [经历] 注入、sensitivity 默认 + schema 不暴露、episode 不进 md 且 saveFromMd 不墓碑、**写入者白名单门禁**
  （commonMain 里 `facts.put(` 只允许 BuiltinTools 1 / FactExtractor 1 / MemoStore 2）。

验收：core jvmTest **316 绿**（305+11）；core android 181、app 19 无回归（合计 516，0 失败）；golden 全部未重录；
commonMain `grep "import android"` = 0。

## 3 M2 · artifact 表 + 产物三工具

改动文件：`Ddl.kt`（V3 追加 artifact 表 + idx_artifact_ts，V3 由 6 条变 8 条，仍 user_version=3）、
`Ports.kt`（新增 ArtifactFiles 端口）、`JvmPorts.kt`/`AndroidPorts.kt`（FileArtifactFiles/AndroidArtifactFiles，`files/artifacts/`）、
新 `memo/ArtifactStore.kt`、`BuiltinTools.kt`（save_artifact/list_artifacts/read_artifact；all() 加 artifacts 参数，null 时不注册→旧测试 5 工具不变）、
`AgentChatService.kt`（构造 ArtifactStore + 传 artifacts；currentCid 随 newSession/stream 更新）。

**定案/实现细节**
- 内容寻址：`hash=sha256(正文)`，文件 `<hash>.md`（同内容重复保存不重写文件），DB 行记录 id/title/kind/hash/path/cid/ts。
- **零残留**：文件新写后 insert 失败（含 insert 返回 ≤0）→ 删文件；写文件失败 → 删半截文件且不插行。
- **确定性闭环**：`save` 成功自动 `facts.put(ent=Norm.entity(title), pred=产物, val=title, srcRef=artifact:<id>, kind=fact, trust=0.9)`；
  ArtifactStore 列入 M1 写入者白名单（工具触发通道）。
- `read_artifact{id, offset?}`：一次 ≤1600 字，截断回执给出总字数与下一 offset（M4 修改流程要能取全文，offset 为此裁定落地）。
- kind 接受 article/list/doc/translation，空则 doc。
- 工具数 5→8（BRIEF 五工具上限被本任务书覆盖，记偏差）；`BuiltinTools.all` 新增 `artifacts` 参数默认 null → 不会注册。

新增 `ArtifactStoreTest.kt` 5 条：save→read 原文一致 + hash/路径内容寻址、save 自动 fact 且 srcRef 可反查、list 时间倒序 + 标题过滤 + 缺省 kind、写入失败零残留（文件层失败 & DB 失败两路）、三工具端到端（回执 artifact:<id> #hash8、截断 1600、offset 续读拼回原文、缺参/坏 id 走 ToolFailure）。
改写：`DbSmokeTest` 表清单加 artifact（DDL 变更）；`MemoryV3Test` V3 语句钉住 6→8 条 + 白名单加 ArtifactStore。

验收：core jvmTest **321 绿**（+5）；core android 181、app 19 无回归（合计 521，0 失败）；golden 未重录；commonMain `import android`=0；四门禁通过。

## 4 M3 · recall 指针 + read_chat 邻域原文 + wantRaw 窗口 + 产物联动

改动文件：`ChatStore.kt`（新增 MsgHit/searchHits/hitById/neighborhood；旧 search/windowAround JSON 形态不动 → golden 不破）、
`BuiltinTools.kt`（recall_chat 每行 `- [MM-dd HH:mm] chat/<cid>#<id> 用户：…`，截断 160 字后统一提示「要原文用 read_chat」；
新 `read_chat{cid, msg_id, around?}`；`artifactRefs`/`artifactHintLine` 联动；read_artifact 末尾附引用提示）、
`ContextBudget.kt`（TOOL_TEXT_TOKENS=900、estTokens、clipToTokens：工具原文回执的预算检查）、
`RecentChat.kt`（`buildRawWindow`：问历史类问句→Recall.parse 实词→searchHits top1（优先其他会话）→neighborhood ±3→≤250 tok 窗口块；非问历史/无实词/无命中→null 回落旧 build）、
`AgentChatService.kt`（buildRawWindow 优先，null 回落 build）。

**定案/实现细节**
- 指针 `chat/<cid>#<id>`：read_chat 的 cid 可省略（默认按 id 查到的会话）；给了 cid 但与消息实际会话不符 → ToolFailure 并告知真实 `chat/<实际 cid>`。
- `around` 默认 4、`coerceIn(0,12)`；邻域按「同 cid 内 id 顺序」取（不假设 id 连续，跨会话 id 交错）；锚点行以 `▶ ` 标出。
- 预算：read_chat 回执整段 `clipToTokens(900)`，超预算尾部截断 + 说明「可减小 around 或改用更近的 msg_id」。
- wantRaw 窗口：总预算 250 tok 含头尾说明；逐条累加原文，首条就超则按字符二分裁到预算内并标「窗口已按 250 tok 预算截断」；最终整块 >250 tok 一律返回 null（宁缺不超线）。
- 产物联动：read_chat 窗口内任意一条含 `artifact:<id>` → 附「该轮有产物「<title>」（artifact:<id>），可 read_artifact(id=<id>)」；read_artifact 正文引用别的产物同理（自引用不提示）；title 取不到时降级为只给 id。

新增 `MemoryM3Test.kt` 5 条：recall 指针可被 read_chat 解析（含错 cid 拒绝）、邻域双向角色 + around 上限 12、超预算截断说明且贴近 900 tok、wantRaw 窗口 ≤250 tok + 非问历史/无命中/纯虚词三门控、read_chat/read_artifact 产物联动（含自引用排除）。
改写：`ToolsTest` 工具清单 5→6（新增 read_chat）。

验收：core jvmTest **326 绿**（+5）；core android 181、app 19 无回归（合计 526，0 失败）；golden 未重录；commonMain `import android`=0；四门禁通过。

## 5 M4 · write_article 技能合同 + 产物虚报兜底

改动文件：`Skills.kt`（新技能 `write_article`，triggers=写文章/写一篇/介绍/翻译；四段合同：检索≤5 轮 → save_artifact(kind=article) →
回执带 artifact:<id> → 改稿 read_artifact→重新 save（新 id 旧件不覆盖）→ 译文另存 kind=translation；block() 为它加专门尾叮嘱）、
`AssertionAudit.kt`（CLAIMS 前置 `已保存`/`已写好` → 需 `save_artifact`）、
`AgentApi.kt`（correctLie：产物类谎报不自动补写，文案改为「正文没有落成产物，请重新保存」）。

**定案/实现细节**
- 技能正文只写合同，落盘仍是工具行为（M2 的 save_artifact 确定性闭环），技能不直接碰库。
- 「save_artifact 成功 → preSatisfied 免谎报」：模型在循环内调用时由 `successTools` 自动记录；若未来有确定性直存路径（服务层直接调），
  把 `"save_artifact"` 加入 `preSatisfiedTools` 即可（AgentDisciplineTest 用 `preSatisfied=setOf("save_artifact")` 验了这条通路）。
- 谎报更正：save_artifact 无法确定性补写（正文要模型重出）→ correctLie `catchUpTool=null`，文案与便签类区分。
- 未做（任务书外）：按注册表有无产物工具裁剪 write_article 步骤（同 web_lookup 的 hasWebSearch 剥离）；当前无产物工具时模型会照步骤调而失败报错。

新增测试：
- `commonTest/MemoryM4Test.kt` 2 条：技能四触发词命中 + 合同要点逐条钉住（≤5 轮 / artifact:<id> / 新 id 旧件不覆盖 / translation 不覆盖原文）；
  `已保存`/`已写好` 无 save_artifact 判谎报、有则不判、历史引用不判、便签口径不受影响。
- `AgentDisciplineTest` +3 条：终答宣称已保存但没调 save_artifact → 更正且不自动补写产物；真调 save_artifact 成功后不误判；preSatisfied 免谎报。

改写：`SkillsTest` 内置技能清单 3→4（加 write_article）。

验收：core jvmTest **331 绿**（+5）；core android **183**（+2，commonTest 同时在两端跑）、app 19；合计 **533，0 失败**；golden 未重录；commonMain `import android`=0；四门禁通过。

## 6 M5 · 注入预算统一 + 便签过期开关

改动文件：`ContextBudget.kt`（INJECT_BUDGET=950、injectTokens、fitInjections、stripSection；M3 的 900 tok 回执预算同处）、
`AgentApi.kt`（memory.inject 之后、trim 之前调 fitInjections，裁了发工具行「⟡ 注入合计超 950 tok…」；T4 isBlockText 判块语义与 trim 顺序未动）、
`MemoStore.kt`（expireFilterOn()=flag("memoExpireFilter") 默认 on；noteLines 依此过滤过期便签）。

**注入类与裁法**（rank 低→高裁）：技能块（只裁正文尾巴，保留前缀+步骤骨架，附「技能正文已按注入预算截断」）→ 历史窗口（尾部截断，<24tok 整块换省略标记）
→ 产物回读（role=tool 消息；尾部截断，<16tok 整块换省略标记）→ memo 块 [备忘] 段整段去掉（便签）→ memo 块其余尾部截断（事实/经历/设定，兜底保留块头+</memo>）。
裁减目标已扣掉截断提示本身 tok，单次只释放所需量（+二分粒度）。

**偏差/裁定**
- 任务书括号「技能（最后裁…）」与「>」链（技能排最后=最低保留优先级）字面相反 → **取「>」链为准**：技能最先被裁但只裁正文尾巴；如 8T 本意是技能留到最后请指出再改。
- 「产物回读」在本仓实现为 role=tool 的工具回执（read_chat/read_artifact 的长回读），M3 已在源头限长（900 tok / 1600 字），M5 只把它们计入合计并兜底再裁。
- versionName 同步升 0.1.1（任务书 APK 名 `v0.1.1-vc45` 如此），不只动 versionCode。

新增 `MemoryM5Test.kt` 4 条：超 950 先裁技能尾巴且合计 ≤950；极紧预算下按 事实>便签>历史>回读 顺序裁（事实保留、便签去掉、历史/回读换省略/截断、技能只剩骨架）；
未超预算一字不动；过期便签默认过滤 + `memoExpireFilter=false` 翻转恢复注入。

## 7 收口（vc45）

- 门禁：core jvmTest **336**、core testDebugUnitTest **183**、app **19** = **538 条 0 失败**（XML 实读）；golden 未重录；commonMain `grep "import android"`=0。
- versionCode=45、versionName=0.1.1（`composeApp/build.gradle.kts`）。
- APK：`~/dl/pocketorca-bot-v0.1.1-vc45-debug.apk`，md5 `489a275e8a2dfe62a211e0470fcbb738`（未装真机）。
- 8T 侧 md5 对账挂账（8T 无 ~/dl 目录，任务书注明 8T 侧挂账）；STATUS 已更新（v0.1.1 + 1215 行）。
- 未决：M5 技能裁减方向（见上偏差）；write_article 无产物工具时不剥步骤（同 web_lookup 的 hasWebSearch 机制未接）。
- 流程偏差：M2/M3 的 `composeApp/AgentChatService.kt` 接线前几轮 commit 漏 add（只 `git add core docs`），已于 M5 后单独补交 `[D2-M2/M3] 补交 composeApp 接线`；APK 一直由工作树构建，内容不受影响。
