# BC 阶段开工评估（1212 · BC-0）

> 裁决顺序不变：ARCH v0.2 ＞ BRIEF v0.1.0 ＞ TASKBOOK ＞ STATUS。
> 本文件是**执行前的风险台账与工序**，不新增产品口径；与 BRIEF 冲突处以 BRIEF 为准，冲突点已单列在 §5。

## 1 结论（先行）

1. BC 可以开工，**迁移面实测 6,243 行**（不是台账里 ~4,700 的估算），最大块是 MemoStore 988 + FactStore 769 + ChatStore 536。
2. 原计划的 **SQLDelight 已实测否决**（证据见 §3），改为「裸驱动薄端口 + SQL 逐字节照搬」。这是唯一与 BRIEF 字面不一致处，属实现手段偏差，不改验收标准。
3. 已落地 BC-0 基建并通过：`:core` 独立 KMP 模块（android + jvm 双目标）、`Db` 端口、DDL 与 LLM 侧逐字节一致、5 条 JVM 单测全绿、Android AAR 编译通过。
4. 下一步不是直接翻译，而是**先录 golden、先冻结断言分母**——顺序反了就无法证明「平移不改行为」。

## 2 实测基线（本机实测，非估算）

| 组 | 文件 | 行数 | 迁移方式 |
|---|---|---|---|
| A 纯逻辑 | ExtractLogic 271 · FactLogic 362 · InjectLogic 322 · MemoLogic 640 · Norm 237 · Recall 375 · RouteLogic 90 · MemoryWindows 102 | **2,399** | 机械翻译 + 单测随迁 |
| B 存储 | FactStore 769 · MemoStore 988 · ChatStore 536 | **2,293** | SQL/文件格式原样，换端口 |
| C 端口 | MemoPort 131 · AgentPorts 44 · LlmCall/LlmRound/AgentSession 107 | **282** | 接口直译 |
| D 网络/循环 | AgentLoop 255 · HttpLlmPort 248 · ApiBase 120 · CompactLogic 223 · CompactClient 108 · AgentApi 107 · PlainChatRunner 73 · ExtractClient 135 | **1,269** | 逻辑搬，HTTP 换 Ktor |
| 合计 | | **6,243** | 作废组（MCP/Speech/RAG 索引/llama.cpp）不搬 |

Android 依赖点实测只有 6 个 API：`Context` / `SharedPreferences` / `Log` / `SQLiteDatabase` / `Cursor` / `ContentValues`。**没有 Service、没有 Intent、没有反射**——这是能整体平移到 commonMain 的硬前提。

存储形态两条腿：
- **FactStore** → SQLite `facts` 表（SQL 全部运行时拼接：`"SELECT " + COLS + " FROM facts WHERE ..."`，共 12 处 rawQuery/execSQL）。
- **MemoStore** → 纯文件层（`files/memo/{soul,user,memory,today,archival,proposals,deleted}.md`，tmp+fsync+rename 原子写，.bak 回滚，版本号跟 soul+user hash 走）。
- **ChatStore** → SQLite `msg`/`seg` 表（schema 见 `Ddl.kt`，与旧版逐字节一致）。

## 3 已否决方案：SQLDelight（证据）

- 2.0.2 的 `Transacter.Transaction.endTransaction(Boolean)` 是 **internal**，公共代码只看到 `$runtime` 后缀，接不进去 → 事务只能走裸 `BEGIN IMMEDIATE`。
- 更要命的：绑定参数序号 **Jdbc 驱动 0 基、Android 驱动 1 基**，同一份公共 binder 在两端必有一端错位（本机 jvmTest 实测 `ArrayIndexOutOfBoundsException: Index 7 out of bounds for length 7`）。
- 旧代码 SQL 全是字符串拼接，`.sq` 静态编译根本表达不了，SQLDelight 在这个项目里只剩一个「驱动容器」价值，而这个价值可以用 **60 行 expect/actual** 拿到，且参数语义由我们自己钉死（1 基，与 JDBC/Android 原生一致）。
- 结论：**不用 SQLDelight**。依赖表里只保留 `org.xerial:sqlite-jdbc`（jvm 侧，单测用）。

## 4 风险台账（R1–R10，每条带可验证判据）

| # | 风险 | 判据（怎么算消解） | 对策 |
|---|---|---|---|
| R1 | org.json → kotlinx.serialization 语义差（`put` 抛异常规则、`optXxx` 默认值、数字/布尔字符串化、字段顺序） | golden 字节比对通过 | 不直接换类型：在 core 里写 `JsonObj` 薄封装，逐条复刻 `optString/put` 语义并单测 |
| R2 | `SimpleDateFormat` + 时区/locale 差异 | 固定时间戳 + 固定时区下 todayLine/date/mmdd 输出一致 | kotlinx-datetime + 显式 TimeZone；测试锁 Asia/Shanghai |
| R3 | MemoStore 原子写（tmp+fsync+rename）在 KMP 上丢语义 | JVM 真文件测试：断电模拟（写一半）后 .bak 恢复 | `FilePort` 端口（android/jvm 都走 java.io.File），API 限定 writeAtomic/read/rename/list |
| R4 | 并发写覆盖（revision 乐观锁） | 并发单测：两协程同时 put 同一 (ent,pred) 只留一条 live | 所有记忆写入串行到单 worker（Mutex），revision 比较失败重读重试 1 次 |
| R5 | Ktor SSE 与旧 HttpURLConnection 行为差（分块边界、超时、非 200 处理） | 假服务端回放：分块切在 UTF-8 中间、中途断开、401 | 复用 A 阶段 `KtorChatService` 的 SSE 解析，补 3 条异常单测 |
| R6 | 5 工具里 `recall_chat` 要走原文层 SQL | 单测：跨会话关键词召回命中旧消息 | 只读 bot.db 的 `msg` 表，SQL 与旧 `ChatStore.search` 一致 |
| R7 | 上下文预算默认 8K 与 golden 固定窗口混淆 | golden 用例三要素写死在 fixture 里（facts/窗口/历史条数） | 产品默认 8K 与测试窗口值分开，fixture 记 2048 |
| R8 | 设备 SQLite 版本（部分索引 WHERE） | minSdk 29 = SQLite 3.28，支持部分索引（3.8+） | 真机冷启建库验证 |
| R9 | 迁移面 6,243 行，一块做完成不可回滚 | 每阶段一个 commit，jvmTest 只增不减 | 已 `git init` 并提交 A 阶段基线（97e8846），后续逐阶段 commit |
| R10 | 磁盘仅剩 4.2G，单次 build 掉 1–2G | 每阶段前 `df -h` 检查 ≥3G | 必要时清 `~/.gradle/caches` 旧版本产物 |

## 5 与 BRIEF 的偏差（须用户知情）

1. **SQLDelight → 裸驱动端口**（§3）。验收仍按 BRIEF：SQL 与 schema 原样搬、golden 对齐旧输出。
2. BRIEF 写「C 占大头 ~4700 行」，实测含 ChatStore 与 D 组共 6,243 行。体量差 33%，工期按实测走。
3. iOS：本轮只加 `jvm` 目标供单测，iOS 目标仍未入 Gradle（Linux 无 xcodebuild，如实记偏差）。

## 6 门禁怎么落（BC 专用）

- **先录 golden**：用旧 Java 源码 + 最小 android shim（SQLite/Cursor/ContentValues/Context/SharedPreferences/Log，底层接 sqlite-jdbc）编成 JVM 可执行，对固定 fixture 跑 `AgentApi` 组装链，落 `golden/*.json`。**golden 必须是旧代码生成的**，否则「平移等价」无从谈起。
- **三要素钉死**：facts fixture（`fixtures/facts.json`）、窗口值（2048）、历史条数（6 条），三者写进 golden 文件名，产品默认值改动不影响它。
- **常量 md5**：S0 原文、抽取 prompt、四张表 DDL 存 `const val` + 测试算 md5 比对。
- **断言分母**：`LlamaLogicTest` 3,052 条里筛出「不碰 RAG/MCP/Speech/HTML 源码断言」的可迁清单，A 阶段开工冻结，之后只增不减。
- **commonMain 无 android.***：`grep -rn "android\." core/src/commonMain` 必须为 0。

## 7 工序与验收（每步独立可回滚）

| 步 | 内容 | 验收 |
|---|---|---|
| BC-0 ✅ | `:core` KMP 模块 + `Db` 端口 + DDL + 5 单测 + Android AAR | `:core:jvmTest` 5/5、`:core:assembleDebug` 通过 |
| BC-1 | android shim + golden 录制器 + 断言分母清单冻结 | 同一 fixture 连跑两次输出字节一致；清单落盘 |
| BC-2 | A 组 2,399 行逻辑平移 + 测试随迁 | 每类迁完 jvmTest 增加条数与台账登记一致；golden 首条通过（InjectLogic 块文本） |
| BC-3 | B 组存储层（FactStore/MemoStore/ChatStore）+ FilePort | 文件原子写、.bak 恢复、revision 并发单测全绿 |
| BC-4 | C 端口 + D 网络/循环（Ktor SSE、ApiBase、CompactLogic） | 假服务端回放 3 场景 + 工具循环 mock 端点 |
| BC-5 | 5 工具 + ToolRegistry + 接到 UI（ChatStore 换 agent loop） | 真机：能聊、能调 now/calc/note/remember/recall_chat |
| BC-6 | 端到端 + 记忆跨会话 + 门禁全跑 | 冷启→对话→重启→问到旧事能答；四门禁全绿 |

## 8 待用户裁决（不阻塞，先按本文件执行）

1. SQLDelight 偏差（§5-1）是否接受——**建议接受**，理由是可运行证据，不是偏好。
2. golden 录制用「旧 Java + shim」路线是否接受（替代方案：从 S25 上真机导出现网注入块，需手动操作、不可重复）。
