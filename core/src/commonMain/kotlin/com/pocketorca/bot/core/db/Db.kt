package com.pocketorca.bot.core.db

/**
 * 薄 SQL 端口：SQL 字符串与旧 LLM 侧逐字节一致（FactStore/MemoStore 全是运行时拼接，
 * 上不了 .sq 静态编译）。只把 Android SQLite 的绑定层换成裸驱动。
 *
 * 参数位从 1 开始（与 JDBC / Android 原生一致），按 args 顺序绑定。
 *
 * BC-3 补齐（对齐 android.database.sqlite.SQLiteDatabase 的三处语义，B 组前置）：
 *  - [exec] 返回受影响行数（旧码 6 处 `update(...)>0` 判成功）；
 *  - [insert] 返回 rowid / -1（旧码 `long id=db.insert(...)` 后 `id>0` 校验；
 *    冲突被 IGNORE 掉时 Android 返回 -1，这里同样返回 -1）；
 *  - [Conflict] 复刻 CONFLICT_ABORT/IGNORE/REPLACE。
 *
 * 单写者：并发串行化在平台实现内做（JVM/Android 都是同一把可重入锁，
 * 复刻 SQLiteDatabase 的单连接语义）；不在此接口暴露锁，避免每个实现各写一套。
 */
interface Db {
    /** 执行写/DDL，返回受影响行数（DDL 与 CREATE 返回 0）。 */
    fun exec(sql: String, args: List<Any?> = emptyList()): Int

    fun execAll(sqls: List<String>) = sqls.forEach { exec(it) }

    /**
     * INSERT 便捷原语（等价 Android `insert` / `insertWithOnConflict`）。
     * cols 顺序即 VALUES 顺序，SQL 由实现按 `INSERT [OR IGNORE|REPLACE] INTO t(c1,c2) VALUES(?,?)` 生成。
     * @return rowid；冲突被忽略或插入失败返回 -1。
     */
    fun insert(
        table: String,
        cols: List<String>,
        values: List<Any?>,
        conflict: Conflict = Conflict.NONE,
    ): Long

    /** 查询：每行按列序号取值，mapper 返回 T。 */
    fun <T> query(sql: String, args: List<Any?> = emptyList(), mapper: (Row) -> T): List<T>

    /** 单值便捷：取第一行第一列的字符串，无行返回 null。 */
    fun stringOrNull(sql: String, args: List<Any?> = emptyList()): String? =
        query(sql, args) { it.str(0) }.firstOrNull()

    /** 单值便捷：COUNT(*) 之类，无行返回 0。 */
    fun longOrZero(sql: String, args: List<Any?> = emptyList()): Long =
        query(sql, args) { it.long(0) }.firstOrNull() ?: 0L

    fun <T> tx(block: () -> T): T

    fun close()
}

/** 与 SQLiteDatabase.CONFLICT_* 对应的冲突策略子集。 */
enum class Conflict { NONE, IGNORE, REPLACE }

interface Row {
    fun str(i: Int): String
    fun strOrNull(i: Int): String?
    fun long(i: Int): Long
    fun int(i: Int): Int
    fun dbl(i: Int): Double
    fun isNull(i: Int): Boolean
}

/** 两个实现共用的 INSERT 语句拼装，保证 SQL 形态一致（列序 = ContentValues 插入序）。 */
internal fun insertSql(table: String, cols: List<String>, conflict: Conflict): String {
    val verb = when (conflict) {
        Conflict.NONE -> "INSERT"
        Conflict.IGNORE -> "INSERT OR IGNORE"
        Conflict.REPLACE -> "INSERT OR REPLACE"
    }
    val names = cols.joinToString(",")
    val slots = cols.joinToString(",") { "?" }
    return "$verb INTO $table($names) VALUES($slots)"
}
