# BC-3b：MemoStore 全平（用户拍板 A 方案）

日期：1212 · jvmTest **89 绿** · `:core:assembleDebug` 通 · 对拍 **43 步全等**

## 一、交付

| 内容 | 位置 |
|---|---|
| `MemoStore` 988 行 → Kotlin（含 V5 迁移 / val 重解析 / 双写 / 7 个页面 JSON API） | `core/src/commonMain/.../memo/MemoStore.kt`（含 `factStore` 惰性装配） |
| SHA-256（common 实现，替 `java.security.MessageDigest`） | `core/.../memo/Sha256.kt` |
| JVM 端口实现 | `core/src/jvmMain/.../port/JvmPorts.kt`（FileMemoFiles / MapFlagStore） |
| Android 端口实现 | `core/src/androidMain/.../port/AndroidPorts.kt`（AndroidMemoFiles / PrefsFlagStore） |
| 场景 + 录制 + 对拍 | `tools/golden/scenarios/memostore.json` · `rec/ProbeMemoStore.java` · `probe-memostore.sh` · `MemoStoreGoldenTest.kt` |

## 二、对拍口径（43 步）

每步四项：`lastError` / 返回值（含 7 个页面 JSON）/ **文件树（14 个已知文件 + 目录里出现的任何新文件，归一化后长度+sha）** / **facts 全表 20 列**。
覆盖：构造期三件事（建 7 文件 / V5 迁移 / 启动衰减）· 设定读写 · 版本号三连（同内容复用 / 变内容 +1）· buildFor/hitLines/resident/noteInject/bumpSession/blockVersion · fileListJson/fileGet(today/archival 派生)/fileSave(设定·system·记忆)/fileRevert · considerRule(规则命中 + 低置信进 proposals) · addProposals(含重复合并) · listJson · acceptProposal(事实/身份两种走向) · ignoreProposal · deleteEntry/undoLastDelete/purgeDeleted · rawEntries/prefixTokens/saveUserNote。

## 三、坑与偏差（全部有证据）

1. **`readRaw` 的「缺失 vs 异常」被 golden 抓出来**：旧实现「文件不存在」返回 `""`（非 null），只有读异常才 null。`reparseLegacyOnce` 因此**在 bak 缺失时也会跑一遍空解析并写扫描标记**。第一版把它当「无源 → no-source」，第 0 步文件树就炸（`facts-v6b.reparse.done.md` 长度 36 vs 14）。已改为独立 `readRawOrNull()` 保留两种语义。
2. **CJK 文件名必须钉 locale**：jvmTest 在 `LC_ALL=C` 下 `sun.jnu.encoding=ASCII`，中文名全变 `??.md` 互相覆盖（BC-2b 已踩，这次在 `core/build.gradle.kts` 里给 Test 任务钉 `LC_ALL=C.UTF-8`，一次修死）。
3. **时区必须代码里钉**：`TZ` 环境变量在 fork 的 test/probe JVM 里不可靠（实测差一天）。改为两侧 `TimeZone.setDefault(Asia/Shanghai)`。
4. **旧 `System.currentTimeMillis()` 不可注入处**（buildFor 的 [今天]、considerRule/deleteEntry/undo/purge 的时间戳、tombstone 的 deleted_at）：新实现走注入时钟（生产等价），golden 比对时归一化：13 位毫秒 → `<ts>`、`YYYY-MM-DD` → `<date>`、UUIDv7 整体 → `<uuid>`。
5. **UUID 归一化后「按 id 排序」不可比**（uuid 内嵌毫秒不同）→ facts 表两侧排序后比集合。
6. **旧 `MemoLogic.Block` 没有 toString**（默认 Object 身份串）→ 探针按字段序列化 `{text,tokens,hits,truncated,skipped}` 再比。
7. **归一化要做在结构层，不能做在文本层**：第一版对 JSON 文本正则替换时间戳，`<ts>` 直接变成非法数字字面量，解析器抛 `NumberFormatException`。改为解析后按 canonical 形式比对（数字 ≥1e12 → `<ts>`，字符串内嵌日期也归一）。
8. **`Log.i/Log.w` 不搬**；`sha256` 的 "hashCode 兜底" 分支不可达故不保留（`Sha256` 纯实现，jvmTest 用 JDK 对拍 12 个长度边界）。

## 四、下一步（BC-3c）

`ChatStore` 536 行（msg/seg 表；`insert` 吃 rowid、`seg` 走 `Conflict.IGNORE`、`update ... WHERE cid=? AND seg=? AND id>?` 形态）。B 组平完后闭合 hits/resident 的现算证据链。
