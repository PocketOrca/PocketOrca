package com.pocketorca.bot.core.db

/**
 * 薄 SQL 端口：SQL 字符串与旧 LLM 侧逐字节一致（FactStore/MemoStore 全是运行时拼接，
 * 上不了 .sq 静态编译）。只把 Android SQLite 的绑定层换成 SQLDelight 驱动。
 *
 * 参数位从 1 开始（与 SQLDelight bindXxx 一致），按 args 顺序绑定。
 */
interface Db {
    fun exec(sql: String, args: List<Any?> = emptyList())

    fun execAll(sqls: List<String>) = sqls.forEach { exec(it) }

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

interface Row {
    fun str(i: Int): String
    fun strOrNull(i: Int): String?
    fun long(i: Int): Long
    fun int(i: Int): Int
    fun dbl(i: Int): Double
    fun isNull(i: Int): Boolean
}
