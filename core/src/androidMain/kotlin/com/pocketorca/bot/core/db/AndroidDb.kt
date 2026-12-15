package com.pocketorca.bot.core.db

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase

/**
 * Android 侧实现：直接走 android.database.sqlite（1 基参数位，与 JDBC 侧同约定）。
 * bot 自有库从第一天写对：打开即 create-if-not-exists，不承接 LLM 侧旧库。
 *
 * 并发：所有入口在 [lock] 上同步（可重入），Java 监视器可重入，tx 内调 exec 不互锁。
 * SQLiteDatabase 自身已串行化写，这里再加一层是为了 JVM/Android 行为同一（tx 嵌套判定也吃 [txDepth]）。
 */
class AndroidSqliteDb private constructor(private val db: SQLiteDatabase) : Db {

    private val lock = Any()
    private var txDepth = 0

    override fun exec(sql: String, args: List<Any?>): Int = synchronized(lock) {
        if (args.isEmpty()) {
            // execSQL 无返回值；UPDATE/DELETE 的受影响行数走 compileStatement
            val st = db.compileStatement(sql)
            try {
                st.executeUpdateDelete()
            } finally {
                st.close()
            }
        } else {
            val st = db.compileStatement(sql)
            try {
                bind(st, args)
                st.executeUpdateDelete()
            } finally {
                st.close()
            }
        }
    }

    override fun insert(table: String, cols: List<String>, values: List<Any?>, conflict: Conflict): Long =
        synchronized(lock) {
            require(cols.isNotEmpty()) { "insert($table): 空列集（Android nullColumnHack=null 同义报错）" }
            require(cols.size == values.size) { "insert($table): cols/values 长度不等" }
            val cv = ContentValues(cols.size)
            cols.forEachIndexed { i, name -> put(cv, name, values[i]) }
            val flag = when (conflict) {
                Conflict.NONE -> SQLiteDatabase.CONFLICT_NONE
                Conflict.IGNORE -> SQLiteDatabase.CONFLICT_IGNORE
                Conflict.REPLACE -> SQLiteDatabase.CONFLICT_REPLACE
            }
            // 返回 rowid；IGNORE 命中时 Android 返回 -1（与 JVM 侧一致）
            db.insertWithOnConflict(table, null, cv, flag)
        }

    override fun <T> query(sql: String, args: List<Any?>, mapper: (Row) -> T): List<T> = synchronized(lock) {
        // rawQuery 只吃字符串数组（旧实现同样全转串）；列亲和比较无碍，LIMIT?/表达式比较须逐条核
        val sel = if (args.isEmpty()) null else args.map { it?.toString() }.toTypedArray()
        db.rawQuery(sql, sel).use { c ->
            val out = ArrayList<T>(c.count)
            while (c.moveToNext()) out.add(mapper(CursorRow(c)))
            return out
        }
    }

    override fun <T> tx(block: () -> T): T = synchronized(lock) {
        if (txDepth > 0) return block()
        db.beginTransaction()
        txDepth++
        try {
            val r = block()
            txDepth--
            db.setTransactionSuccessful()
            r
        } finally {
            db.endTransaction()
        }
    }

    override fun close() = synchronized(lock) { db.close() }

    private fun put(cv: ContentValues, name: String, v: Any?) {
        when (v) {
            null -> cv.putNull(name)
            is String -> cv.put(name, v)
            is Boolean -> cv.put(name, if (v) 1L else 0L)
            is Int -> cv.put(name, v.toLong())
            is Long -> cv.put(name, v)
            is Double -> cv.put(name, v)
            is Float -> cv.put(name, v.toDouble())
            else -> cv.put(name, v.toString())
        }
    }

    private fun bind(st: android.database.sqlite.SQLiteProgram, args: List<Any?>) {
        args.forEachIndexed { i, v ->
            val idx = i + 1
            when (v) {
                null -> st.bindNull(idx)
                is String -> st.bindString(idx, v)
                is Boolean -> st.bindLong(idx, if (v) 1L else 0L)
                is Int -> st.bindLong(idx, v.toLong())
                is Long -> st.bindLong(idx, v)
                is Double -> st.bindDouble(idx, v)
                is Float -> st.bindDouble(idx, v.toDouble())
                else -> st.bindString(idx, v.toString())
            }
        }
    }

    companion object {
        fun open(context: Context, name: String = "bot.db"): AndroidSqliteDb {
            val db = context.openOrCreateDatabase(name, Context.MODE_PRIVATE, null)
            db.execSQL("PRAGMA foreign_keys=ON")
            val out = AndroidSqliteDb(db)
            BotDdl.create(out)
            // P0-1/1b：v1→v2 迁移，迁移前备份（补 BC-3c 记的「SQLiteOpenHelper 生命周期不搬」缺口）
            if (BotDdl.needsMigrate(out)) {
                try {
                    val src = context.getDatabasePath(name)
                    val dir = java.io.File(context.filesDir, "backup")
                    dir.mkdirs()
                    src.copyTo(java.io.File(dir, "bot-v1-${System.currentTimeMillis()}.db"), overwrite = false)
                } catch (_: Throwable) {
                }
            }
            val n = BotDdl.migrate(out)
            if (n < 0) android.util.Log.w("BotDdl", "v3 migrate failed; keep old index")
            return out
        }
    }
}

/**
 * android.database.Cursor 的取值：数值列按 long 取（SQLite 动态类型），
 * 文本列按字符串取，isNull 用原生判空。
 */
private class CursorRow(private val c: Cursor) : Row {
    override fun str(i: Int): String = c.getString(i) ?: ""
    override fun strOrNull(i: Int): String? = if (c.isNull(i)) null else c.getString(i)
    override fun long(i: Int): Long = c.getLong(i)
    override fun int(i: Int): Int = c.getInt(i)
    override fun dbl(i: Int): Double = c.getDouble(i)
    override fun isNull(i: Int): Boolean = c.isNull(i)
}
