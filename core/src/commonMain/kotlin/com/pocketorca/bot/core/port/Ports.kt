package com.pocketorca.bot.core.port

/**
 * 平台端口：把旧 Java 里吃 android Context 的三件事（文件 / 偏好开关 / 时钟）抽成接口，
 * 让 memo 层进 commonMain。
 *
 * 语义逐条对齐旧实现，尤其「缺失」与「读异常」必须区分：
 * 旧 `readRaw()` 对不存在的文件返回 ""、对读异常返回 null，二者会导致完全不同的分支
 * （空内容 → 回落默认；null → 走 .bak 兜底 + 记 lastError）。所以读结果不能塌成 String?。
 */

enum class ReadStatus { OK, MISSING, ERROR }

class ReadOut(val status: ReadStatus, val bytes: ByteArray = ByteArray(0)) {
    val text: String
        get() = bytes.decodeToString()
}

/** 记忆文件层（旧 files/memo/ 目录）。名字是逻辑名（不含目录）；旧 file(name) = name + ".md" 的规则在 MemoStore 里保留。 */
interface MemoFiles {
    fun exists(name: String): Boolean
    fun length(name: String): Long
    fun read(name: String): ReadOut

    /** 覆盖写；sync=true 时须 fsync（旧 FileOutputStream.getFD().sync()）。 */
    fun write(name: String, bytes: ByteArray, sync: Boolean = true): Boolean
    fun delete(name: String): Boolean
    fun rename(from: String, to: String): Boolean
}

/**
 * 产物原文文件层（M2）：内容寻址文件（文件名=内容 hash），与 MemoFiles 同语义的读结果区分
 * （缺失 vs 读异常）。由平台层注入，commonMain 只持接口。
 */
interface ArtifactFiles {
    fun exists(name: String): Boolean
    fun write(name: String, text: String): Boolean
    fun read(name: String): ReadOut
    fun delete(name: String): Boolean
}

/** 偏好开关（旧 SharedPreferences 的布尔读；默认值语义由调用方给）。 */
interface FlagStore {
    fun getBool(key: String, def: Boolean): Boolean
    fun putBool(key: String, value: Boolean)
}

/** 记忆文件逻辑名（旧 MemoStore 常量，字符串值逐字节一致）。 */
object MemoNames {
    const val DIR = "memo"
    const val SETTING = "设定"
    const val MEMORY = "记忆"
    const val SYSTEM = "system"
    const val SOUL = "soul"
    const val USER = "user"
    const val LEGACY_MEMORY = "memory"
    const val FLAG_MIGRATED = "facts-v5.done"
    const val FLAG_REPARSED = "facts-v6b.reparse.done"
    const val TODAY = "today"
    const val ARCHIVAL = "archival"
    const val PROPOSALS = "proposals"
    const val DELETED = "deleted"
    const val VERSION_FILE = "version"
    const val MAX_RESIDENT = 6
}
