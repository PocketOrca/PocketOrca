# 模块 D · 执行纪律 + 技能层（1213，vc22）

任务书：BRIEF-v0.1.0-1212 §模块 D。代码在 `core/`，UI 侧接入在 `composeApp/.../net/AgentChatService.kt`。

## 交付

| 项 | 落点 | 状态 |
|---|---|---|
| 技能层加载器 + 内置 3 个 SKILL.md | `core/.../skills/Skills.kt`（`Skills.match` 纯函数 + `Skills.block`） | ✅ |
| 技能注入 | AgentChatService：命中即追加独立 `role=user` 块，前缀 `【系统注入·技能】` | ✅ |
| 工具失败自动重试 1 次 | `AgentLoopRunner(retryOnFailure=true)`：同工具同参再调一次，仍失败则明示「已自动重试 1 次仍失败」 | ✅ |
| 证据回读兜底 | `AgentLoop.evidence()`：瘦身后空串 → 「工具没有返回内容。不要编造结果…」 | ✅ |
| 3 轮上限 | **未按 BRIEF 改，保持 16**（用户 1213 裁决） | 偏差① |
| 熔断（同工具同参连续 2 次） | 既有，BC-5 已测 | ✅ |

## 偏差

1. **轮数上限 16 ≠ BRIEF 3**：用户 1213 明示「保持 16，记偏差，后续测试再优化」。理由：4B 常在一轮吐多个工具调用，3 轮在多工具串联（记账+算账）场景顶到上限；防死循环真正靠熔断。`AgentDisciplineTest.maxRoundsStays16()` 钉住该值，防有人顺手改回 3 而不自知。
2. **SKILL.md 以 Kotlin 内联常量承载，未放 `core/src/commonMain/resources/skills/`**：KMP 的 `commonMain/resources` 双端读取没有通用路径（Android 走 assets、JVM 走 classpath，需额外 expect/actual 或 compose-resources 插件），v0.1.0 以内联字符串承载正文，内容仍是 SKILL.md 格式（四段齐全，测试校验）；文件化读取 + 模型自写 skill 属 v0.1.x。
3. **技能块注入位置=App 层而非 core 的 MemoPort**：core 的 `MemoryPort.inject` 只负责事实/原文层；技能属于「按用户这句话选技能」，与记忆无关，放在请求组装处最直接。若将来 core 独立成 SDK，再下沉为 core 的 `SkillPort`。

## 技能清单与触发词

- `note_organize` 便签整理（配 note）：便签/待办/清单/整理笔记/备忘/记下来/记到便签/列一下待办
- `simple_calc` 记账算账（配 calc+note）：算一下/算算/计算/多少钱/等于多少/加减/乘以/除以/记账/总共花了/合计
- `web_lookup` 联网查（配 now、web_search，E 阶段接真工具）：查一下/查查/搜一下/搜索/最新/新闻/多少钱一/现在几点/今天几号/天气

**刻意排除「记一下/帮我记」**：这两句由 `WriteIntent` 确定性写入事实层（vc21），技能再让模型调 note 会双写、口径冲突（`SkillsTest.writeIntentPhrasesDoNotTriggerNoteSkill` 钉住）。

## 注入口径（三条硬约束）

1. 技能块只能作独立 `role=user` 消息（Qwen 模板禁第二条 system，实测 500）。
2. 必须以 `【系统注入·` 开头——`MemoLogic.lastUserText` 据此跳过，不拿技能正文当用户问题去检索事实（vc21 同类坑）。
3. 技能块追加在用户问题之后、「历史对话」块之后；顺序=问题→历史→技能，实测小模型对「最后一条 user」的遵从度最高。

## 验收

- 单测：`SkillsTest` 8 条（命中/不命中/WriteIntent 不抢/优先级/块前缀四段），`AgentDisciplineTest` 5 条（16 轮钉住/失败重试成功回读/重试仍失败标注/空结果兜底/轮数上限停止）。
- 全量：core jvmTest + composeApp = **159 条 0 失败**（原 146 + 13）。
- 门禁：`commonMain` `android.` 引用 = 0；`:core:assembleDebug` 通过；DDL md5 常量测试（DdlConstantTest）在 jvmTest 内通过。
- 旧对拍：`AgentLoopFakeServerTest` 传 `retryOnFailure=false` 保持与旧 Java 逐请求等价（重试为新增行为，不掺进对拍）。

## 真机回测与 vc23 纠正（1213，实际由 agent 用 adb+ADBKeyboard 中文注入完成）

vc22 三句实测（用户先跑，我复现）：
- 「算一下23.5×4是多少」→ `23.5×4 = 94` ✅（skill matched=simple_calc，calc 工具）
- 「帮我查一下明天天气」→ `查不到明天天气。` ✅（skill matched=web_lookup，如实说查不了）
- 「帮我记住：我的车是黑色途观」→ **`你说过：我的车是黑色途观，我对花生过敏。`** ❌

**根因（非猜测，diag.log + bot.db 实据）**：vc21 注入文案写的是「直接告诉用户记住了即可，**不要再说「已记」当作自己做过的动作**」——4B 把后半句理解成「不许确认」，于是转去复述最近对话内容；同时历史块（RecentChat）照旧注入，把回复带到「花生过敏」旧事上。两条叠加，确认句彻底跑偏。

**vc23 修法（两条）**：
1. **写入全确定性短路**：命中 WriteIntent 后直接写事实层 + 直接 `Delta("已记住：<内容>")` 并 close，**不进模型**。确认句没有需要模型发挥的地方，短路后零幻觉、零等待（实测首字 0.01s，原 2–15s）。写失败回「没记住，写入出错了：…」。
2. 写入轮不再注入历史块（该动手时不让它翻旧账）。

**vc23 复测（同机同模型 Qwen3.5-4B）**：记住「我的车是白色奥迪」→ 秒回 `已记住：我的车是白色奥迪`；问「我的车是什么」→ `白色奥迪`（新事实覆盖旧值）；算账 → `12.5×8 = 100`；查天气 → `查不到明天天气，我现在还没法联网查。` 四项全过。

**测试手法（可复用）**：`adb shell input text` 只吃 ASCII，中文用 ADBKeyboard：装 `ADBKeyboard.apk` → `ime enable/set com.android.adbkeyboard/.AdbIME` → `am broadcast -a ADB_INPUT_B64 --es msg <base64>`；坐标来自 `adb exec-out screencap -p` + `~/bin/adb_ocr.py`（原生分辨率 OCR，直接给像素中心，S25 是 1080×2340 不用换算）。测完**必须把默认输入法切回** `com.samsung.android.honeyboard/.service.HoneyBoardService`。

## 真机验证（待用户）

装 vc22 后，在 diag.log 应看到：
- 「算一下 23.5*4 是多少」→ `skill matched=simple_calc` → 工具行 `⟡ calc(...)`
- 「帮我查一下明天天气」→ `skill matched=web_lookup`（v0.1.0 尚无 web_search，模型应如实说查不了，不得编造）
- 「帮我记住：我的车是黑色途观」→ 只有 `write-intent`（不出现 skill 命中）
