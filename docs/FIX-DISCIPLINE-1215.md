# FIX-DISCIPLINE-1215 执行文档（D1-T1…T5）

日期：1215 · 基线 729e5e8 · HEAD `ee7dc45` · 5 commit
门禁：jvmTest **305**（285+20）· core android testDebugUnitTest **181** · app **19** · `:core:assembleDebug` 通过 · APK vc44
APK：`~/dl/pocketorca-bot-v0.1.0-vc44-debug.apk` md5 `055066df474c735900e24a57067f7aa0`

## T1 工具失败语义结构化
- 新增 `ToolFailure(message)` 异常；`AgentLoopRunner` 工具调用 catch：ToolFailure 与其它 Throwable 都计入「工具执行失败」（此前未知工具/禁用工具/非法 JSON 参数计为成功，失败熔断永不触发）。
- 未知工具 / 禁用工具 / 非法 JSON 参数 三处 throw ToolFailure；`BuiltinTools` 四处缺参 throw ToolFailure（remember 无 text、note 无 text、search 无 query、calc 无 expression）。
- 工具消息文案统一 `工具执行失败：<clip(message)>`。
- 测试：ToolsTest 改写 1（缺参从"成功回执"改为失败前缀）+ 新增 4。

## T2 StuckDetector 卡死检测
- 新增 `StuckDetector`（阈值可注入）：同工具同参重复**第 4 次**停（第 2 次允许真执行探测进展，第 3 次起回放上次结果且照常计数——不改会死循环）；连续失败 3 次停（T1 结构化失败是前提）；交替 A/B 判停（修掉旧熔断被交替参数绕过跑满 16 轮的 bug）。
- 判停语义与 T3 解耦：回放照常计数，预算不重置。
- `AgentDisciplineTest` 改写 1（连续同参熔断 → 第 4 次停）+ 新增 4（第 2 次执行、交替 A/B、失败 3 次、回放计数）。
- **偏差**：`AgentLoopFakeServerTest` 对拍场景 `loop_dup_fuse` 断的是旧熔断语义（旧=第 2 次拦截）。按边界铁律不重录 golden：测试内双侧归一化（旧熔断文案 ↔ 新回放文本折成同一标记；熔断标记行过滤），偏差记于此。

## T3 RunBudget 硬预算
- 新增 `RunBudget(maxRounds=16, maxToolCalls=24, maxWallMs=300_000, maxTotalTokens=0)`，每项可关；轮数与旧 `maxRounds` 注入值取小（测试兼容）。
- 检查点：每轮开始（wall/token）+ 每个工具调用前（toolCalls）。超限：emitTool 状态行（不进正文）→ auditFinal → done(200) 收工。
- stats 增加 `tool_calls/rounds/wall_ms`；时钟可注入（测试禁 sleep）。
- 测试新增 3（工具数预算、wall 预算、stats 字段）。

## T4 ContextBudget 修正
- 顺序改 **compact → inject → trim**：注入块必须参与预算计算（旧顺序 inject 在 trim 后，注入块不计入预算，200K 窗口时溢出）。
- trim 保留**前导 system 与首个真实用户轮之前的头部消息**（旧实现重建时把 index 0 的 system 一起丢掉）。
- 轮次边界排除 `【系统注入·` 前缀 **且** `InjectLogic.isBlockText` 块（vc234 教训：S0 正文含 `<memo v=N>`，必须严格判块不能只看前缀）。
- 输出预留比例化 `min(max(1024, window/5), 16384)`（固定 1024 在 200K 窗口形同虚设）；迟滞：超线才动手（未超不动一字节，保 prompt cache），一次裁到 `budget×75%`。
- **实现期修正（任务书未预见的坑）**：被裁轮内的 assistant/tool/注入块若按"非 user 消息保留"会变孤儿消息撑爆预算（实测 8K 窗口裁后 est=8328 > target=4915）。改为只保留首个真实用户轮之前的头部消息；被裁的块靠下轮 inject 幂等重建（测试钉死恰好 1 条）。
- trim 前后实测一例：`longHistory(10,900)` est=12762（8K 窗口 budget=6554）→ 裁 7 轮后 est=3832 ≤ target=4915。
- 测试：ContextBudgetTest 新增 8。

## T5 确定性写入对审计可见
- `AgentApi.Request`/`AgentLoopRunner` 加 `preSatisfied: Set<String>`；`successTools` 以其初始化。
- `AgentChatService`：WriteIntent 直写 remember 成功 → `preSatisfiedTools.add("remember")`，随 Request 传入；模型回「已记住」不再被误判谎报补执行。
- 测试新增 2。

## 门禁口径（1215 用户拍板改定）
- 旧口径 `grep -rn "android\." core/src/commonMain` =0 被 4 处假阳性误伤（`WebScorer.kt` 域名白名单字符串 `developer.android.com` + 3 处注释字样，W4 web_lookup 引入的合法数据/文档）。**用户拍板：口径改为 `grep -rn "import android" core/src/commonMain` =0**（实测 =0），只拦真正的安卓 API 引用，不再误伤域名串与注释。

## 未决项
- vc44 未装真机；动作断言更正/预算状态行真机表现待验收。
- `docs/FIX-DISCIPLINE-1215.md`、任务书回执、STATUS 已同步 8T（md5 对账见回执）。
