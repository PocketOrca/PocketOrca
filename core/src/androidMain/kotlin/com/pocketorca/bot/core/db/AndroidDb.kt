package com.pocketorca.bot.core.db

import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase

/**
 * Android 侧实现：直接走 android.database.sqlite（1 基参数位，与 JDBC 侧同约定）。
 * bot 自有库从第一天写对：打开即 create-if-not-exists，不承接 LLM 侧旧库。
 */
class AndroidSqliteDb private constructor(private val db: SQLiteDatabase) : Db {

    private var txDepth = 0

    override fun exec(sql: String, args: List<Any?>) {
        if (args.isEmpty()) db.execSQL(sql) else db.execSQL(sql, args.toTypedArray())
    }

    override fun <T> query(sql: String, args: List<Any?>, mapper: (Row) -> T): List<T> {
        val sel = if (args.isEmpty()) null else args.map { it?.toString() }.toTypedArray()
        db.rawQuery(sql, sel).use { c ->
            val out = ArrayList<T>(c.count)
            while (c.moveToNext()) out.add(mapper(CursorRow(c)))
            return out
        }
    }

    override fun <T> tx(block: () -> T): T {
        if (txDepth > 0) return block()
        db.beginTransaction()
        txDepth++
        try {
            val r = block()
            txDepth--
            db.setTransactionSuccessful()
            return r
        } finally {
            db.endTransaction()
        }
    }

    override fun close() = db.close()

    companion object {
        fun open(context: Context, name: String = "bot.db"): AndroidSqliteDb {
            val db = context.openOrCreateDatabase(name, Context.MODE_PRIVATE, null)
            db.execSQL("PRAGMA foreign_keys=ON")
            val out = AndroidSqliteDb(db)
            BotDdl.create(out)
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
