# BC-2 平移台账（逐类登记，条数只增不减）

规则：每平一个类在这里登记一行 —— Kotlin 文件、对拍用例数、单测条数、与旧行为是否字节等价。
「对拍」= 用旧 Java 实现跑同一批输入（tools/golden/probe-*.sh）生成 golden，Kotlin 侧逐条重放比对，**不是手写期望值**。

| 类 | Kotlin 文件 | 旧行数 | 对拍用例 | 单测方法 | 等价性证据 | 备注 |
|---|---|---|---|---|---|---|
| Norm | `core/src/commonMain/.../memo/Norm.kt` | 237 | 68（`golden/norm.json`） | 12（NormTest）+ 1 全量对拍（NormGoldenTest） | 68/68 逐条相等 | 全角空格/`trim` 语义差异已修（复刻 Java `trim`，只去 ≤U+0020）；月/年平移复刻 `Calendar.add` 的月末钳制 |
| Json | `core/.../json/Json.kt`（新基建，旧实现用 org.json） | — | — | 6（JsonTest） | 转义/数字/字段顺序逐字节复刻 org.json | R1 对策；`JObj`/`JArr` 插入序 + `\/`/`\u2026` 转义 |
| MemoLogic | `core/.../memo/MemoLogic.kt` | 640 | 96（`golden/memologic.json`） | 12（MemoLogicTest）+ 1 全量对拍 | 96/96 等价 | Java `trim`/`split` 语义单独复刻（`JavaText.kt`）：`split("\n")` 丢尾空串、全角空格不裁 |
| InjectLogic | `core/.../memo/InjectLogic.kt` | 322 | 60（`golden/inject.json`） | 9（InjectLogicTest）+ 1 全量对拍 | 60/60 等价 | S0 md5 与旧实现一致；ensureSystem/ensureBlock 的 0/1/2 返回值逐例比对 |
| FactLogic | `core/.../memo/FactLogic.kt` | 362 | 51（`golden/factlogic.json`） | 8（FactLogicTest）+ 1 全量对拍 | 51/51 等价 | InjectLogic.fieldsFromLine 的编译依赖，随批平移；`line()` 对拍只取 ts=0（时区不进证据链） |
| 端到端注入块 | 上述两类组合 | — | 5（`golden/e2e/*.json`） | 1（InjectE2EGoldenTest） | 5/5 块文本逐字节 + messages 串逐字节 + md5 | 输入为旧端口落盘快照（setting/hits/resident/ver/today），证明注入链等价 |
| Extract | `core/.../memo/ExtractLogic.kt` | 271 | 112（`golden/extract.json`：clipInput 7+buildPrompt 4+stripFence 7+parse 24+absolutize 16+catOf 15+clean 9+confStr 13+stripConf 11+toLine 2+常量/SYS 2） | 7（ExtractLogicTest：vc238A–AE + vc245A–D 行为断言）+ 1 全量对拍（ExtractGoldenTest） | 112/112 等价（parse 按 rows/dropped/failed/errKind 结构化比，errKind 见偏差 9） | SYS 文案 md5 与旧实现一致；提案行/conf 格式化逐例相等 |
| Route | `core/.../memo/RouteLogic.kt` | 90 | 29（`golden/route.json`：常量/actFor 矩阵 15/findHit 6/route 2/line 5） | 5（RouteLogicTest：vc240A–X 全 24 条） + 1 全量对拍 | 29/29 等价 | 四分支矩阵 + 边界 conf=0.7；Norm 折叠（大小写/全角/尾标点/空白）；[测] 分层回归 |
| MemoryWindows | `core/.../memo/MemoryWindows.kt` | 102 | 16（`golden/memwin.json`：常量/header 3/build 12） | 1（MemoryWindowsTest：vc147A–D 共 12 条）+ 1 全量对拍 | 16/16 等价（ts=0 的 header 走真实时钟，只校验格式） | 块身份 chat/<cid>#<首条 id>、700 边界不拆、maxChars<200 回退、多会话交错 |
| Recall | `core/.../memo/Recall.kt` | 375 | 98（`golden/recall.json`：parse 51+window 21+score 15+rank 6+fallback 5） | 7（RecallTest：vc233A–AD 行为断言）+ 1 全量对拍（RecallGoldenTest） | 98/98 等价；score 双精度走 `Double.toString` 逐串相等 | 回放集 recall@3/@1 与旧实现同序列（commonTest 内复刻 `java.util.Random` LCG）；parse 的 split 正则/去重/8 词块上限逐例钉值；窗口算术用 kotlinx `DateBased.plus`（Date 域加法，与 Calendar.add 同语义） |

## 已记录的偏差与修正

1. **`String.trim()` 语义**：Kotlin 的 `trim()` 按 Unicode 空白去字符，会把全角空格 U+3000 也去掉；旧 Java 只去 ≤U+0020。→ 加 `jTrim()` 复刻 Java 语义。若不复刻，「　妈妈」会归一成「妈妈」，与旧库 key 不一致。
2. **月/年平移**：`Calendar.add(MONTH,-1)` 在 3-31 会钳到 2 月末。kotlinx-datetime 的 `DatePeriod` 直接加会溢出到 3-03；改为先钳日再构造。
3. **`LocalDate.plus` 是扩展函数**，需显式 import；用 `fromEpochDays(toEpochDays()+n)` 更省依赖。
4. **录制器 locale 缺陷（BC-2b 修）**：`LC_ALL=C` 时 JVM `sun.jnu.encoding=ASCII`，`设定.md`/`记忆.md`…被映射成同一个 `??.md`，五个文件互相覆盖——旧 5 例 golden 的 `[设定]` 段装的其实是 `记忆.md` 投影（事实行），不是设定文本。`record.sh` 已钉 `LC_ALL=C.UTF-8`，5 例重录，块长/md5 全变（如 hit_resident 352→223 字节）。**旧 golden 的「字节确定」只证明了确定性，不证明语义正确。**
5. **`[今天]` 用的是真实时钟**：旧 `MemoStore.buildFor` 调 `InjectLogic.todayLine(System.currentTimeMillis())`，record.sh 的 `now` 参数传不进去。录制器改为从旧块里抽出 `today` 落盘，Kotlin 侧按落盘值重放；golden 因而「同日重录字节一致，跨日重录 today 会变」。
6. **JSON 键序**：golden 由 JVM 版 `org-json.jar`（JSON-java，HashMap）序列化，键序不是 Android org.json（LinkedHashMap 插入序）。structured 输出（parse/plan/build/msgs）按 JSON 结构比较（键序无关）；`messages` 两键场景实测键序与 Android 插入序一致，端到端仍做整串 + md5 字节比对。
7. **`String.split("\n")`**：Kotlin 保留尾空串、Java `limit=0` 丢弃；`entryLines`/`appendOrMerge`/`removeEntry` 用 `javaSplitLines(keepTrailing=…)` 复刻。
8. **FactLogic.line 的时区**：旧实现走 `Norm.mmdd(ts)`（系统时区），对拍只取 `ts=0`（mmdd 为空），避免把机器时区混进等价证据；时区相关行为由 Norm 的 golden（固定 Asia/Shanghai）覆盖。
9. **parse 失败文案的异常类名不可复刻**：旧实现 `"JSON 解析失败: " + t.getClass().getSimpleName()` 拿到的是 org.json 的 `JSONException`；common 层自己的解析器抛 `IllegalArgumentException`。改为稳定文案 `JSON 解析失败: JsonParseException`，golden 侧比对 **errKind 分类**（empty/no-array/truncated/json-error），三条稳定文案（空回复/没有 JSON 数组/截断）的原文由 ExtractLogicTest 钉死。**别为了让文案相同去伪造异常类名**。
10. **org.json 的宽松解析必须复刻**：Android JSONTokener 接受单引号字符串（`[{'ent':'我'}]` 旧运行时解析成功）。`JObj` 解析器原先只吃双引号 → `Json.kt` 的 `value()`/`str()` 已放宽到 `"` 与 `'` 开引、同种引号结束。不改就是「旧版能抽、新版报错」的行为漂移。
11. **`confStr` 必须 HALF_UP**：`String.format("%.2f")` 用的是 BigDecimal 精确值的 HALF_UP；`kotlin.math.round` 是 rint（.5 进位到偶数），0.125→0.12、0.005→0.00、0.805→0.80 全错。改 `floor(x*100+0.5)`，13 个边界值对拍相等。
12. **`Row.val` → `Row.value`**：`val` 是 Kotlin 关键字；字段改名、语义不变（与 FactLogic.Row.value 一致）。

13. **MemoryWindows 包名 rag/ → memo/**：新工程没有 RAG 目录（索引属 E 组作废），窗口是记忆链路的一部分，归 `memo/`。`MAIN_CID` 与旧 `rag/ChatStore.MAIN_CID` 同值（"main"），且**由 `probe-memwin.sh` 用 sed 从真实 ChatStore.java 抽取后注入替身**——替身不许手写常量值，否则就是自己给自己发合格证。
14. **`header` 的时间格式**：旧 `SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)` → Kotlin 手工 padStart 拼；时区由参数传入（golden 钉 Asia/Shanghai）。`ts<=0` 走真实时钟，**不进 golden**（不可回放），单测只校验格式。
15. **`cid == null || cid.length()==0` → `isNullOrEmpty()`；`content.trim()` → `jtrim()`**：前者等价，后者必须 jtrim（全角空格不裁）。

## 对拍怎么跑

```bash
tools/golden/record.sh 1797037200000   # 5 例端到端（旧 shim 链）
tools/golden/probe-logic.sh            # 60+96+51+98 例纯逻辑（旧 Java 直编）
tools/golden/probe-extract.sh          # 112 例 ExtractLogic
tools/golden/probe-route.sh            # 29 例 RouteLogic
tools/golden/probe-memwin.sh           # 16 例 MemoryWindows（MAIN_CID 从真实源码抽）
./gradlew :core:jvmTest                # 79 条 jvmTest 全绿才算过
```

## 下一批（A 组剩余）

**A 组 2,399 行已全部平移完（BC-2 收工）**：Norm 237 · FactLogic 362 · MemoLogic 640 · InjectLogic 322 · Recall 375 · ExtractLogic 271 · RouteLogic 90 · MemoryWindows 102。jvmTest **79** 绿，`:core:assembleDebug` 通过，commonMain `grep android.` = 0。
**下一站 BC-3（B 组存储层）**：FactStore 769 · MemoStore 988 · ChatStore 536，开工前先补 Db 三缺口（exec→Int / insert→Long / INSERT OR IGNORE|REPLACE）+ common 层 Mutex 单写者。

**纠正一条旧口径**：端到端 hits/resident 换「新实现现算」与 ExtractLogic 无关——hits 来自 FactStore 查询 + Recall.rank，**必须等 BC-3 存储层**（FactStore 未平，库在 SQL）。所以证据链闭合点推迟到 BC-3 之后，别再按旧笔记在 A 组内找它。
