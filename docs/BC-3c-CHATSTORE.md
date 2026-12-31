# BC-3c：ChatStore 全平

日期：1212 · jvmTest **91 绿** · `:core:assembleDebug` 通 · 对拍 **45 步全等**

## 一、交付

| 内容 | 位置 |
|---|---|
| `ChatStore` 536 行 → Kotlin（msg/seg、append 幂等、分支 stale、翻页/窗口/检索、seg 快照、clearAll） | `core/src/commonMain/.../memo/ChatStore.kt` |
| 场景 + 录制 + 对拍 | `tools/golden/scenarios/chatstore.json` · `rec/ProbeChatStore.java` · `probe-chatstore.sh` · `ChatStoreGoldenTest.kt` |

## 二、对拍口径（45 步）

每步比对：`ret`（append/segStart/setStats/updateContent/markStale/count/clearAll 的返回）/ `rows`（all/recent 的 Turn 串）/ `out`（page/windowAround/search/historyJson/segList 的 JSON，语义等价）/ **msg 整表 11 列** / **seg 整表 8 列**。

覆盖：`segStart`（正常/空 info/null info/info 非法 ctx）· `append` 4/5/6 参形态、cid/role 为 null、重复幂等 -1、空内容 -1、seg=0 自动取最新、seg 不存在时补空快照 · `setStats` 命中/不命中 · `updateContent` 命中/空内容/不存在 · `markStale` 区间条数 · `markStaleOne` · `page`（beforeId=0 最新页、beforeId 中段、limit 0/999）· `windowAround`（正常/anchor≤0）· `search`（中文、`%`/`_` 转义、纯空白）· `historyJson` · `recent`（limit 0/999/无消息 cid）· `all` · `latestSeg` · `segList` · `count` · `clearAll` · 空段 prune（连续两次 segStart 只留一段）。

## 三、偏差（如实）

1. **`SQLiteOpenHelper` 生命周期不搬**：`onCreate/onUpgrade/backupBeforeUpgrade/dropAll` 属库打开层。bot 首版库由平台 open 时按 `BotDdl` 建（v1 schema 直接对齐旧 v5 最终形态），无旧库要升级，故不做 v1→v5 逐版 ALTER 与文件级备份。**若将来导入旧 LLM 用户数据，必须补迁移链**（v1→v5 的 ALTER 语句在旧源码 176–201 行，行为已由本文件对拍口径外的迁移层负责）。
2. `Log.i/Log.w` 观测点不搬。
3. `System.currentTimeMillis()` 全部走注入时钟 `now`（生产默认系统钟）。`ensureSeg.started_ts` 因此与 golden 录制时不同——两侧把 ≥13 位数字归一为 `<ts>` 再比；消息 `ts` 由场景固定，不受影响。
4. `db.delete(...)` 用 `exec("DELETE ...")` 等价实现（受影响行数语义一致）。
5. `row()` 对 `branch_of/stale/n_tok/n_ms/f_ms` 的逐列 try/catch 兜底 0（旧库列缺失场景）不再需要：库 schema 由 BotDdl 保证全列，直接读。

## 四、坑

- **`segStart` 的 prune 在插入前跑**：连续两次 `segStart` 且中间无消息 → 第二次把第一个空段删掉后 `latestSeg+1` 又回到同号（对拍里 step 33/34 钉住了这个行为，勿"修"成自增不回收）。
- **`append` 的 seg 缺行会补空快照**：显式传一个不存在的 seg（如 7）会 `ensureSeg` 插一行，`latestSeg` 随之跳到 7；`segList` 因此出现 1/2/3/7。这是旧行为（UI 分隔卡要对得上），照搬。
- **`page` 的 `LIMIT` 是字符串拼接**（`min(limit,200)` 只防注入非必需），`recent`/`search` 的 `LIMIT ?` 是字符串绑定、依赖 SQLite 对 LIMIT 的数值转换——两种形态都逐字节照抄，别统一。
- **golden JSON 键序**：org-json.jar 是 HashMap 键序、Android org.json 是插入序，`out` 只能做语义比较（`GoldenSupport.jsonEquivalent`），不能比原文。

## 五、下一步（BC-4）

C 端口 + D 网络/循环：Ktor SSE、ApiBase、AgentLoop、CompactLogic；验收=假服务端回放 3 场景 + 工具循环 mock。B 组平完，`hits/resident` 现算证据链的闭合点在接入 agent loop 后做。
