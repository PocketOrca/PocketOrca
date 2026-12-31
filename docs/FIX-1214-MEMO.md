# 记忆系统 P0 修复实现与偏差（1214，vc43）

方案：`~/PocketOrca-bot-FIXPLAN-MEMO-1214.md`（md5 `03c350b4`）；审计：`~/PocketOrca-bot-AUDIT-MEMO-1214.md`（md5 `6f5ae622`）。
基准 vc38/da2b0ee → 本包 vc43（versionCode=43，md5 `e7ffc7a06fc84d34e0577ed865a5c742`）。
门禁：jvmTest 280 + android 173 + app 19 = **477 绿 0 失败**（基线 467 + 新增 10）。

## 已实现（方案 → 实现）

| 项 | 方案 | 实现落点 |
|---|---|---|
| P0-4 停止落原文层 | §4 | `composeApp/core/ChatStore.kt` finish() 删 `&& !stopped` |
| P1-3 写库刷 writeStamp | §5 | `FactStore.onWritten` 回调（put 同值/插入/saveFromMd 三处触发）；`MemoStore.facts()` 注入 `writeStamp = now()`。推荐的一处改全覆盖形态 |
| P0-2 冻结按 cid | §2 | `MemoPort`：全局缓存 → `LinkedHashMap<cid,Frozen>`（accessOrder，LRU 上限 16）；`MemoryPort` 接口加 scopeKey 重载（默认 "main"，golden 不动）；`AgentApi.Request.scopeKey` 全链透传；`ChatStore.onSessionChange` → `MainActivity` → `AgentChatService.newSession(cid)`（bumpSession + dropFrozen(cid)） |
| P0-3 批内仲裁 | §3 | `FactExtractor.doRun` 倒序去重，败者 `RouteLogic.Action.asProposal()` 降级进 proposals |
| P0-1/1b DDL v2 | §1.2 | `BotDdl.VERSION=2` + `V2`（索引按 kind 分流）+ `needsMigrate/migrate`（幂等，失败 -1 保留旧索引）；Android `filesDir/backup/bot-v1-<ts>.db`、JVM `<path>.v1.bak` 迁移前备份 |
| P0-1 remember 分流 | §1.3 | `BuiltinTools.remember`：显式 pred 直接用；否则 `Norm.predicateIn(content)`，空或"备忘" → `kind="note"`；`FactStore.put` note 分支按 val 查重（noteRow）+ IGNORE 双保险，撞索引返回旧 id 不报失败 |
| P0-1 渲染/注入 | §1.4 | `FactLogic.line` note → `- [备忘] MM-dd 原句`；`MemoLogic.build` 新增 notes 参数（[备忘] 段：[常驻] 后、命中行前，与常驻共享 RESIDENT_TOKENS=120，最多 4 条）；`MemoStore.noteLines/noteRows`（updated DESC）；`FactStore.resident` SQL 加 `kind<>'note'` |
| 新测试 10 条 | §6 | MemoryInvariantTest 2 / NoteKindDedupTest 1 / DdlV2ConstantTest 2 / SessionFreezeTest 2 / ExtractBatchConflictTest 2 / StoppedReplyPersistTest 1 |

## 偏差（如实记）

1. **golden 不重录，测试侧归一**：note 行渲染属有意变更，`GoldenSupport.normNoteRender` 把 `- [备忘] MM-dd ` 归一回旧裸句形态后再比（FactLogicGoldenTest / FactStoreGoldenTest / MemoStoreGoldenTest 三处 + jsonDiff/dumpFiles）。MemoStoreGoldenTest `rawEntries` 新实现会列出 [备忘] 行（记忆.md 现以 `- [` 开头），测试侧过滤后比——**这是行为变化**：记忆.md 稳定区条目枚举现在含备忘行。
2. **saveFromMd NOTE 剥前缀**：回存时剥 `- [备忘] MM-dd ` 再查重/落库，防前缀滚雪球（方案未写，实现补上）。
3. **[备忘] mmdd 取 ts>0 优先、否则 updated**（方案只写 MM-dd，note 行 ts 恒 0）。
4. **E2eMemoryTest 语义更新**：无结构 remember 现走 [备忘] 段不再进 [常驻]，断言改验 noteLines + buildFor。
5. **MIGRATIONS 九条未动**：DdlConstantTest md5 `142268e9…` 仍绿（对拍只到 v1）；新增 DdlV2ConstantTest 钉 V2 四条。
6. **Frozen 结构比方案多带 epoch**：bumpSession 后按 cid 判新会话强制重算需要它。

## 挂账（真机三项，S25 手输，中文无法 adb 注入）

1. 「记住：车是黑色途观」→「记住：我对花生过敏」→ 新会话问「我的车？」必须答得出（P0-1）。
2. 点「＋新对话」问无关问题 → 注入块不带上一会话冻结（P0-2，看 diag inject）。
3. 长回答读到一半点停止 → 新会话问「刚才说什么」能检索到残句（P0-4）。
