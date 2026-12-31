# FIX-1219：真机系统性测试问题修复（vc60 / vc60b）

真机测试报告见 `~/PocketOrca-bot-TEST-1219.md`。本文件记每条的根因、改法与验证。

## 1 WriteIntent 问句/提醒漏判（P0-1/2）
- 根因：`parse()` 先 `trimEnd('吗','吧'…)` 再 `isQuestion` →「明天会下雨吗？」被剥成陈述句写进记忆；提醒类只比对命中的 verb（「别忘了」≠「提醒我」）。
- 改：先判问句再剥语气词；UNSUPPORTED 增加 rest0.startsWith / 「提醒我(?!的)|到点叫我|叫我起床」正则。
- 验证：单测 2 条；真机「记住，明天会下雨吗？」→ facts 18→18（不写，走模型）；「别忘了提醒我周三买牛奶」→ `write-intent unsupported` + 固定文案，facts 不变。

## 2 RECALL「历史」泛化 + 泛词注入（P0-4）
- 根因：`RecentChat.RECALL_WORDS` 含裸「历史」→「讲讲唐朝的历史」判回忆问句 → 注入别会话旧文+尾注强指令 → 4B 拒答；非回忆问句里 `pickByQuery` 任一实词命中即注入，泛词（历史）把无关旧会话拖进来。
- 改：RECALL_WORDS 去「历史」，改为「历史 ∧ (对话|聊天|会话|记录|消息)」；`pickByQuery` 过滤 GENERIC_TERMS（历史/新闻/天气/消息/资料/内容/事情/东西/情况/问题/信息）；`buildRawWindow` 对「刚才/刚刚」优先同会话命中。
- 验证：单测 3 条；真机「讲讲唐朝的历史」正常长篇回答（36s，无拒答）；「刚才你讲的是什么水果」按本会话答「苹果」。

## 3 write_article 读写分路 + 确定性落盘 + 重复产物（P0-3）
- 根因：触发词「介绍」把「把《X 介绍》那篇读一下」拉进写文章 → 4B 重写并另存重复 artifact；4B 实测 2/2 只出正文从不调 save_artifact；输出格式模板被 4B 照抄成假「已保存：…（artifact:1 #a3）」（还会编 hash）。
- 改：
  - `Skills.matchAll` 纠删 `READ_MARKER`（读一下/念给/打开/那篇…）命中时跳过 write_article；
  - 技能正文加读向指引（读旧文章走 list_artifacts/read_artifact）；step4 注明 artifact 编号只能来自工具真实返回；输出格式改成「直接写完整正文，不要自己写回执行/不要编编号——落盘后系统会补」；
  - `AgentApi.Request.articleFallback`（skill 命中才传）：a) 终答宣称已保存但没调 save_artifact → auditFinal 里先自动落盘再更正；b) 正文写完没宣称（done 时）→ 自动落盘并追加「已保存：…」回执；「（已停止）」不代存；
  - AgentChatService：`articleBody` 去回执行/更正行/标题前寒暄行，`articleTitle` 取「标题：/题目：/#」行，≤24 字；正文 <80 字（只有回执没正文）不代存，走原「如实更正」；
  - `ArtifactStore.save` 同 title+hash 幂等返回旧件（不插重复行）。
- 验证：真机「帮我写一篇关于秋天的短文」→ 0 工具调用 → `auto-save artifact title=秋天…` → 产物新增 + 回执；「把PocketOrca-LLM 介绍那篇读一下」→ read_artifact{id:3} 全文复述，artifact 数不变。
- 未验证：标题清洗「题目：」前缀只过编译未再上机（逻辑简单）。

## 4 日期算术确定性（P0-5）
- 根因：无日期算术，4B 把 4 天答成 5 天/2 天并乱调 `calc(expr=3)`。
- 改：`ActionIntent.dateContext(text, nowMs)`：问日期（哪/几号/什么时候/几天/星期几…）时注入 `【系统注入·日期】今天是 … 周X`；句中有相对日期短语（下周三/明天/…）时算好目标日+星期+还有 N 天；尾注「不要心算，没有日期时别自补还有几天」。AgentChatService 在 time-block 前注入。
- 验证：单测 1 条（2026-12-19 → 下周三=12-23 还有 4 天）；真机「下周三去杭州，还有几天？」→「还有4天。」；「我什么时候去杭州出差？」→「你下周三（2026-12-23）去杭州出差。」（无乱补天数）。

## 5 便签读向短路 + 倒装便签（P0-6 / P1-9）
- 改：`ActionIntent.isNoteRead`（便签 + 查看/列出/有什么/记了什么/念/读…且非写入）→ AgentChatService 确定性 `note(action=list)` 直接回清单；`ActionIntent.note` 增倒装式 `(把|将)X(记到|写到…)便签`（后随问句则放弃）。
- 验证：真机「便签里都记了什么？」→ `note-read ->` 直接列 便签.md 12 条（含真实便签，非 [备忘] 事实），2s 内回；「帮我把明天要交电费记到便签」→ `note-intent content=明天要交电费`。

## 6 查证审计误报 + [n] 引用提示（P1-7/8/10）
- `fabricatesWebClaim`：negatives 补 无法联网/没法联网/不能联网/无法获取/没法查/不能查/无法查询/没联网；「来源：」只在后 60 字内跟 URL 或跟 [正文/[摘要/[N] 时才算联网宣称（「来源：- now 工具」「来源：无」不再误报）。
- `AssertionAudit.isHistoryStatement`：回看窗口 12→24 字，并识别引文线索（消息#/回复的是/助手说/引用/原文/引号）→ 引用旧消息里的「已保存：…」不再被当本轮谎报。
- 素材块回答要求补「正文引用句末标 [编号]（取素材块 [正文 N] 的 N）」；web_lookup 技能输出格式同步。
- 验证：真机「现在几点？明天是几号？」→ 正确回答且无「未经查证」更正；「查一下2026年诺贝尔物理学奖得主是谁」→ 正文带 [1][2] + 来源链接（Citations 表 3 条）；单测 2 条（引用不算谎报 / 多泛词不注入）。

## 7 记忆冲突 supersede（P1-11 代码侧）
- 根因：`RouteLogic.findHit` 只认精确 (ent,pred)，(我,配偶生日) 与 (我老婆,生日) 键不同 → 两条都 live，旧值永不 supersede。
- 改：新增 `findSimilar`（两侧 ent/pred 非空且一方包含另一方算同一事项）+ `routeSimilar`；`FactExtractor` 改调 `routeSimilar`。`findHit`/`route` 保持旧 Java 对拍等价（golden 不破坏）。
- 验证：golden/jvmTest 376 全绿（含 RouteGoldenTest）；真机未复测（等下一次自然抽取）。
- 未做（需用户拍板）：设备上 6 条历史垃圾事实（明年=2027年/2046 year/era/生肖=鸡/农历=甲辰/二十年）与本次测试写入的数据未清理。

## 门禁
vc60 / vc60b：core jvmTest 376 + core android 214 + composeApp 33 = **623 全绿**，`:core:assembleDebug` + `:composeApp:assembleDebug` 通过。
APK `~/dl/pocketorca-bot-v0.1.1-vc60-debug.apk` md5 `c3c4593d41bac6e748f1ad16a6004647`，已装 S25 真机并逐项验证。
commit：`8a4f281`（vc60 主体）、`6e18f99`（vc60b 标题/正文清洗 + 技能模板）。
