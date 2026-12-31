# 记忆系统收口（vc29/vc30，1213）

> 目标：把三层记忆从「组件齐、接线缺」补成端到端可用。用户 1213 拍板「先把记忆系统完成，再总结剩余工作」。

## 一、开工前的实际缺口（实测，非推测）

| 层 | 状态 | 缺口 |
|---|---|---|
| 事实层 | 写入/存储/注入/检索全通 | **自动抽取链零运行时调用点**（`ExtractClient`/`ExtractLogic` 只在 golden 测试里跑）→ 陈述句（「我下周三去杭州出差」）永远进不了事实层，4B 只会显式「记住…」 |
| 原文层 | 通 | 记忆页 `recent` 用 `main` cid 查，实际会话 cid 是会话 id → 页面上永远「（暂无）」 |
| 技能层 | 通 | 无缺口（形式偏差：SKILL 正文用 Kotlin 内联常量，非 `resources/skills/*.md`，原因见 MODULE-D-1213） |
| 记忆页 | **A 阶段占位** | BRIEF 模块 E「记忆手工读写可导出可清空」验收项未做 |

## 二、本次实现

1. **`core/memo/FactExtractor.kt`（新，约 130 行）**：旧 `MainActivity.runExtract`（vc238/vc240）编排的等价 Kotlin 化——
   `ExtractClient` 非流式请求 → `ExtractLogic.parse/clean` → `RouteLogic.route` → 高置信直写 `FactStore.put`
   （TOUCH 传 trust=0，不降级手动 trust=1.0）→ 低置信/写失败落 `proposals.md` → `MemoStore.addProposals`。
   单飞用 `Mutex.tryLock()`（= 旧静态 `ExtractTask.BUSY`）；`memoExtract` 关 → `skipped=off`，一个请求都不发。
2. **接线（`AgentChatService`）**：每轮流式成功（status=200 且无 error、正文非空、用户句 ≥4 字）后在 `io` 线程跑抽取，`d()` 落 `diag.log`（`extract rows=… insert=…`）。抽取跟随当前 BYOK 端点/密钥（**不出第三方**，与对话同源）。**首启默认 `memoExtract=true`**（仅当 prefs 无该键时写一次，记忆页可关）。
3. **记忆页实装（`MemoryScreen` + `MemoryAdmin` 接口）**：
   - 事实层清单（`FactStore.rowsJson`，含 `[测]` 标签）、候选事实「采纳/忽略」、原文层会话数 + 最近 8 条（**跨 cid**，`chatStore.all().takeLast(8)`）；
   - 四个开关：注入 / 事实层 / 显式写入 / 自动抽取；
   - 导出并复制（JSON：facts+entries+chats，同时写 `files/export/memory-<ts>.json`）；清空事实层（含候选）、清空会话原文（二次确认）。
4. **新增 core 方法**：`FactStore.clearAll()`、`MemoStore.setSwitch(key,on)`、`MemoStore.clearProposals()`（均为增量，不动既有行为）。
5. **周几修正（偏差，有意改）**：旧 `absolutize` 只替换「下周」→ `下周三` 落库成 `2026-12-20三`（残字 + 日期差 4 天）。新增 `Norm.weekIso`，`下周三/这周三/上周日` 按周一起算得真实日期。golden 用例只含「下周去北京/上周感冒」，不含 周X 组合，112 例仍全等。

## 三、验收

- **测试**：core `jvmTest` **190**（+8：FactExtractorTest：开关关/高置信直写/低置信提案/TOUCH 不降 trust/解析失败/HTTP500/周几修正/单飞）；composeApp **18**；合计 **208 条 0 失败**，golden 全套绿，`commonMain` `android.` 引用 0。
- **真机（S25 RFCYA0LYC1B，本机 llama-server 4B）**：
  - vc29：发「我下周三去杭州出差」→ diag `extract rows=1 insert=1 … ms=2628`，记忆页出现事实（此时日期仍有 12-20 残字 bug）；
  - vc30：清空事实层（按钮实测「已清空事实层（6 条）」）→ 重发同句 → `extract rows=1 insert=1`，页面显示 `- [测] 我：计划 = 2026-12-16去杭州出差`（正确周三）；
  - 原文层最近 8 条正常显示；导出实测 30,221 字符 / 54KB 文件写入 + 剪贴板。
- **产物**：`~/dl/pocketorca-bot-v0.1.0-vc30-debug.apk` md5 `c74adf13`，已装 S25。

## 四、偏差与挂账（如实）

- 抽取 = 每轮成功对话后**多一次模型调用**（temperature=0、max_tokens=700、关 thinking）；BYOK 端点同源，无第三方；默认开、可在记忆页关。
- 抽取写入的行 `src=llm`、`trust=0.65` → 注入行按旧语义标 `[测]`（未经用户确认）。**用户无确认入口**（候选可采纳，直写行暂不能「提升信任」）——属 v0.1.x。
- `proposals` 页不分页（全列）；导出走剪贴板 + 私有目录文件，未接系统分享面板（文件在两个路径都能拿到，属 v0.1.x 打磨）。
- 抽取质量靠模型：4B 偶发漏抽/错抽，conf 门控（<0.7 进候选）兜底；换更大模型即改善，不属代码缺陷。
- `FactExtractor` 与旧实现对拍仅按「链路结果」验证（stats/facts/proposals），未做逐字节 golden（旧实现依赖 Android UI 线程 + llama-server 探活，无法在 JVM 真跑）。
