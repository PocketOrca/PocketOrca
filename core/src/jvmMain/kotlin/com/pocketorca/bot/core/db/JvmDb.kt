package com.pocketorca.bot.core.db

import java.sql.Connection
import java.sql.DriverManager
import java.sql.PreparedStatement
import java.sql.ResultSet

/**
 * JVM 侧实现（单测/桌面）：org.xerial sqlite-jdbc。
 * 参数位 1 基，与 JDBC / Android 原生一致。
 *
 * 并发：所有入口在 [lock] 上同步（可重入，tx 内再调 exec 不互锁），
 * 复刻 SQLiteDatabase 单连接单写者语义——旧 Android 侧靠 db 内部锁，
 * JVM 侧单 Connection 本该如此但没有。
 */
class JdbcSqliteDb(private val conn: Connection) : Db {

    private val lock = Any()
    private var txDepth = 0

    override fun exec(sql: String, args: List<Any?>): Int = synchronized(lock) {
        if (args.isEmpty()) {
            conn.createStatement().use { it.executeUpdate(sql) }
        } else {
            conn.prepareStatement(sql).use { ps ->
                bind(ps, args)
                ps.executeUpdate()
            }
        }
    }

    override fun insert(table: String, cols: List<String>, values: List<Any?>, conflict: Conflict): Long =
        synchronized(lock) {
            require(cols.isNotEmpty()) { "insert($table): 空列集（Android nullColumnHack=null 同义报错）" }
            require(cols.size == values.size) { "insert($table): cols/values 长度不等" }
            val affected = conn.prepareStatement(insertSql(table, cols, conflict)).use { ps ->
                bind(ps, values)
                ps.executeUpdate()
            }
            // Android: CONFLICT_IGNORE 命中时 returns -1；NONE/ABORT 冲突直接抛
            if (affected == 0) -1L
            else conn.createStatement().use { st ->
                st.executeQuery("SELECT last_insert_rowid()").use { rs -> if (rs.next()) rs.getLong(1) else -1L }
            }
        }

    override fun <T> query(sql: String, args: List<Any?>, mapper: (Row) -> T): List<T> = synchronized(lock) {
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

    override fun <T> tx(block: () -> T): T = synchronized(lock) {
        if (txDepth > 0) return block()
        val prevAuto = conn.autoCommit
        conn.autoCommit = false
        txDepth++
        try {
            val r = block()
            txDepth--
            conn.commit()
            conn.autoCommit = prevAuto
            r
        } catch (t: Throwable) {
            txDepth--
            runCatching { conn.rollback() }
            conn.autoCommit = prevAuto
            throw t
        }
    }

    override fun close() = synchronized(lock) { conn.close() }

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
    // 与 Android 侧 open() 对齐：外键约束默认关，显式打开（今日无 FK 表，防分叉）
    db.exec("PRAGMA foreign_keys=ON")
    BotDdl.create(db)
    // P0-1/1b：文件库 v1→v2 迁移，迁移前备份（内存库无文件可备份，直接迁）
    if (path != ":memory:" && BotDdl.needsMigrate(db)) {
        try {
            java.io.File(path).copyTo(java.io.File("$path.v1.bak"), overwrite = false)
        } catch (_: Throwable) {
        }
    }
    BotDdl.migrate(db)
    return db
}
