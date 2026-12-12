package com.pocketorca.bot.core.db

import java.sql.Connection
import java.sql.DriverManager
import java.sql.PreparedStatement
import java.sql.ResultSet

/**
 * JVM 侧实现（单测/桌面）：org.xerial sqlite-jdbc。
 * 参数位 1 基，与 JDBC / Android 原生一致。
 */
class JdbcSqliteDb(private val conn: Connection) : Db {

    private var txDepth = 0

    override fun exec(sql: String, args: List<Any?>) {
        if (args.isEmpty()) {
            conn.createStatement().use { it.executeUpdate(sql) }
        } else {
            conn.prepareStatement(sql).use { ps ->
                bind(ps, args)
                ps.executeUpdate()
            }
        }
    }

    override fun <T> query(sql: String, args: List<Any?>, mapper: (Row) -> T): List<T> {
        val ps = conn.prepareStatement(sql)
        try {
            bind(ps, args)
            ps.executeQuery().use { rs ->
                val out = ArrayList<T>()
                while (rs.next()) out.add(mapper(JdbcRow(rs)))
                return out
            }
        } finally {
            ps.close()
        }
    }

    override fun <T> tx(block: () -> T): T {
        if (txDepth > 0) return block()
        val prevAuto = conn.autoCommit
        conn.autoCommit = false
        txDepth++
        try {
            val r = block()
            txDepth--
            conn.commit()
            conn.autoCommit = prevAuto
            return r
        } catch (t: Throwable) {
            txDepth--
            runCatching { conn.rollback() }
            conn.autoCommit = prevAuto
            throw t
        }
    }

    override fun close() = conn.close()

    private fun bind(ps: PreparedStatement, args: List<Any?>) {
        args.forEachIndexed { i, v ->
            val idx = i + 1
            when (v) {
                null -> ps.setNull(idx, java.sql.Types.NULL)
                is String -> ps.setString(idx, v)
                is Boolean -> ps.setLong(idx, if (v) 1L else 0L)
                is Int -> ps.setLong(idx, v.toLong())
                is Long -> ps.setLong(idx, v)
                is Double -> ps.setDouble(idx, v)
                is Float -> ps.setDouble(idx, v.toDouble())
                else -> ps.setString(idx, v.toString())
            }
        }
    }
}

private class JdbcRow(private val rs: ResultSet) : Row {
    override fun str(i: Int): String = rs.getString(i + 1) ?: ""
    override fun strOrNull(i: Int): String? = rs.getString(i + 1)
    override fun long(i: Int): Long = rs.getLong(i + 1)
    override fun int(i: Int): Int = rs.getInt(i + 1)
    override fun dbl(i: Int): Double = rs.getDouble(i + 1)
    override fun isNull(i: Int): Boolean = rs.getObject(i + 1) == null
}

/** 内存库（默认）或文件库。建表即用。 */
fun createJvmDb(path: String = ":memory:"): Db {
    val url = if (path == ":memory:") "jdbc:sqlite::memory:" else "jdbc:sqlite:$path"
    val db = JdbcSqliteDb(DriverManager.getConnection(url))
    BotDdl.create(db)
    return db
}
