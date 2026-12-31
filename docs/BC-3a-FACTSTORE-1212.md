# BC-3a：FactStore 平移（B 组第一块）

日期：1212 · jvmTest **86 绿** · `:core:assembleDebug` 通 · 对拍 **29 步全等**

## 一、交付

| 内容 | 位置 |
|---|---|
| `FactStore` 769 行 → Kotlin | `core/src/commonMain/.../memo/FactStore.kt` |
| 平台端口（文件/开关/逻辑名） | `core/src/commonMain/.../core/port/Ports.kt` |
| 场景脚本（唯一事实源，两侧共用） | `tools/golden/scenarios/factstore.json` |
| 旧实现录制器 | `tools/golden/rec/ProbeFactStore.java` + `tools/golden/probe-factstore.sh` |
| 新实现重放/对拍 | `core/src/jvmTest/.../memo/FactStoreGoldenTest.kt` |

对拍法沿用 BC-2：**同一份场景脚本，旧 Java 真跑出 golden，Kotlin 逐步重放比对**，不手写期望值。
每步比对四项：`lastError` / 输出行（resident·search·like·updatedSince·supersededRows）/ `extra`（saveFromMd、migrate、reparse、stats、rowsJson 的 JSON 串）/ **整表全 20 列 dump**。

## 二、覆盖面（29 步，8 类写路径全打）

put 新增/同值 touch/改值 supersede/import 冲突 pending/空白归一 · tombstone+purge · resident 打分排序 · search 命中+兜底 · like · markHits · decay（+61 天） · restore · saveFromMd（脏 md：条目+偏好+裸行） · migrateLegacy（含乱写行） · dedupePending · reparseLegacy · rowsJson/stats。

## 三、偏差与修正（全部有证据）

1. **golden shim 事务 bug（重要，已修）**：`shim/SQLiteDatabase.beginTransaction()` 把 `txOk` 置 true，导致抛异常的事务被**提交**——探针一度录出「restore 失败却把旧行 supersede 掉」的假 golden。真机语义是默认失败、只有 `setTransactionSuccessful` 才提交。已改 `txOk=false` 重录。**教训：shim 也要有语义自检，否则 golden 把 bug 固化成"基准"。**
2. **`deleted_at` 时钟**：旧 `tombstone()` 用 `System.currentTimeMillis()`（不可注入），新实现走注入时钟（生产等价）。golden 只比「是否置位」，绝对值不比。
3. **`Log.i/Log.w` 观测点不搬**：无日志端口，`lastError` 全保留。
4. **org-json.jar 是 HashMap 键序**（Android org.json 是插入序，我们的 JObj 同它）→ `extra` 对象只比键集合+值，顺序不比。
5. **shim 异常前缀**：`insert facts :: SQLITE_CONSTRAINT…` 的前缀是替身产物（真机是 `UNIQUE constraint failed`），`lastError` 比对前两侧去掉。
6. **`touch()` 语句形态**：旧实现用 ContentValues 动态列集（trust 有值才写），新实现按 trust>0 选两条定长 UPDATE，结果等价（表格 dump 逐步验证）。

## 四、一个真实行为（不是 bug，记下来防误判）

场景第 15 步 restore 是**失败**的：`我/城市` 存在 pending 冲突行 + 旧 active 行时，`put` 先 supersede 再插入会撞唯一索引 → 事务回滚 → 返回 ""。新旧实现同错同回滚。这说明 **pending 冲突行存在时，同键 restore/put 会失败**，是 vc231 起就有的既有行为，v0.1.x 若做冲突裁决要注意。

## 五、下一步

`MemoStore`（988 行全平，用户 1212 拍板 A 方案：含 V5 迁移/reparse/双写/7 个页面 JSON API）。需要新增：`MemoFiles` JVM/Android 实现、`FlagStore` 实现、MemoStore 探针（文件树 + 内容 + 迁移标记逐步 dump）。
