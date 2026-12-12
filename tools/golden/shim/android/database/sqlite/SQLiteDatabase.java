package android.database.sqlite;

import android.content.ContentValues;
import android.database.Cursor;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.List;

/** JVM shim：SQLiteDatabase。底层接 sqlite-jdbc，SQL 文本原样执行。 */
public class SQLiteDatabase {

    public static final int CONFLICT_ROLLBACK = 1;
    public static final int CONFLICT_ABORT = 2;
    public static final int CONFLICT_FAIL = 3;
    public static final int CONFLICT_IGNORE = 4;
    public static final int CONFLICT_REPLACE = 5;

    public interface CursorFactory { }

    private final Connection c;
    private int txDepth = 0;
    private boolean txOk = true;

    public SQLiteDatabase(Connection c) { this.c = c; }

    public Connection connection() { return c; }

    public void execSQL(String sql) {
        try {
            c.createStatement().executeUpdate(sql);
        } catch (Exception e) {
            throw new RuntimeException("execSQL: " + sql + " :: " + e.getMessage(), e);
        }
    }

    public void execSQL(String sql, Object[] args) {
        try {
            PreparedStatement ps = c.prepareStatement(sql);
            try {
                bind(ps, args);
                ps.executeUpdate();
            } finally {
                ps.close();
            }
        } catch (Exception e) {
            throw new RuntimeException("execSQL(bind): " + sql + " :: " + e.getMessage(), e);
        }
    }

    public Cursor rawQuery(String sql, String[] args) {
        try {
            PreparedStatement ps = c.prepareStatement(sql);
            bind(ps, args);
            ResultSet rs = ps.executeQuery();
            return new Cursor(rs);
        } catch (Exception e) {
            throw new RuntimeException("rawQuery: " + sql + " :: " + e.getMessage(), e);
        }
    }

    public long insert(String table, String nullColumnHack, ContentValues cv) {
        return doInsert(table, cv, "");
    }

    public long insertOrThrow(String table, String nullColumnHack, ContentValues cv) throws android.database.SQLException {
        return doInsert(table, cv, "");
    }

    public long insertWithOnConflict(String table, String nullColumnHack, ContentValues cv, int conflictAlgorithm) {
        String or = "";
        if (conflictAlgorithm == CONFLICT_IGNORE) or = " OR IGNORE";
        else if (conflictAlgorithm == CONFLICT_REPLACE) or = " OR REPLACE";
        else if (conflictAlgorithm == CONFLICT_ROLLBACK) or = " OR ROLLBACK";
        else if (conflictAlgorithm == CONFLICT_ABORT) or = " OR ABORT";
        else if (conflictAlgorithm == CONFLICT_FAIL) or = " OR FAIL";
        return doInsert(table, cv, or);
    }

    private long doInsert(String table, ContentValues cv, String or) {
        List<String> keys = new ArrayList<String>();
        List<Object> vals = new ArrayList<Object>();
        for (String k : cv.keySet()) {
            keys.add(k);
            vals.add(cv.get(k));
        }
        StringBuilder sb = new StringBuilder("INSERT").append(or).append(" INTO ").append(table).append("(");
        for (int i = 0; i < keys.size(); i++) {
            if (i > 0) sb.append(",");
            sb.append(keys.get(i));
        }
        sb.append(") VALUES(");
        for (int i = 0; i < keys.size(); i++) {
            if (i > 0) sb.append(",");
            sb.append("?");
        }
        sb.append(")");
        try {
            PreparedStatement ps = c.prepareStatement(sb.toString());
            try {
                bind(ps, vals.toArray());
                ps.executeUpdate();
            } finally {
                ps.close();
            }
            ResultSet rs = c.createStatement().executeQuery("SELECT last_insert_rowid()");
            try {
                return rs.next() ? rs.getLong(1) : -1L;
            } finally {
                rs.close();
            }
        } catch (Exception e) {
            if (or.contains("IGNORE")) return -1L;
            throw new RuntimeException("insert " + table + " :: " + e.getMessage(), e);
        }
    }

    public int update(String table, ContentValues cv, String where, String[] whereArgs) {
        List<String> sets = new ArrayList<String>();
        List<Object> vals = new ArrayList<Object>();
        for (String k : cv.keySet()) {
            sets.add(k + "=?");
            vals.add(cv.get(k));
        }
        StringBuilder sb = new StringBuilder("UPDATE ").append(table).append(" SET ");
        for (int i = 0; i < sets.size(); i++) {
            if (i > 0) sb.append(", ");
            sb.append(sets.get(i));
        }
        if (where != null && where.length() > 0) sb.append(" WHERE ").append(where);
        if (whereArgs != null) for (String a : whereArgs) vals.add(a);
        try {
            PreparedStatement ps = c.prepareStatement(sb.toString());
            try {
                bind(ps, vals.toArray());
                return ps.executeUpdate();
            } finally {
                ps.close();
            }
        } catch (Exception e) {
            return 0;
        }
    }

    public int delete(String table, String where, String[] whereArgs) {
        StringBuilder sb = new StringBuilder("DELETE FROM ").append(table);
        if (where != null && where.length() > 0) sb.append(" WHERE ").append(where);
        try {
            PreparedStatement ps = c.prepareStatement(sb.toString());
            try {
                bind(ps, whereArgs);
                return ps.executeUpdate();
            } finally {
                ps.close();
            }
        } catch (Exception e) {
            return 0;
        }
    }

    public void beginTransaction() {
        if (txDepth++ > 0) return;
        // 真机语义：事务默认失败，只有 setTransactionSuccessful 才提交（此处曾误置 true，
        // 导致抛异常的事务被提交 → 探针录出「失败也落库」的假 golden）
        txOk = false;
        try {
            c.setAutoCommit(false);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    public void setTransactionSuccessful() { txOk = true; }

    public void endTransaction() {
        if (--txDepth > 0) return;
        try {
            if (txOk) c.commit(); else c.rollback();
            c.setAutoCommit(true);
        } catch (Exception e) {
            throw new RuntimeException(e);
        } finally {
            txOk = true;
        }
    }

    public boolean inTransaction() { return txDepth > 0; }

    public void close() {
        try { c.close(); } catch (Exception ignore) { }
    }

    public int getVersion() {
        try {
            ResultSet rs = c.createStatement().executeQuery("PRAGMA user_version");
            try { return rs.next() ? rs.getInt(1) : 0; } finally { rs.close(); }
        } catch (Exception e) { return 0; }
    }

    public void setVersion(int v) {
        execSQL("PRAGMA user_version=" + v);
    }

    private static void bind(PreparedStatement ps, Object[] args) throws Exception {
        if (args == null) return;
        for (int i = 0; i < args.length; i++) {
            Object o = args[i];
            if (o == null) ps.setObject(i + 1, null);
            else if (o instanceof Integer || o instanceof Long) ps.setLong(i + 1, ((Number) o).longValue());
            else if (o instanceof Double || o instanceof Float) ps.setDouble(i + 1, ((Number) o).doubleValue());
            else if (o instanceof Boolean) ps.setLong(i + 1, ((Boolean) o) ? 1L : 0L);
            else if (o instanceof byte[]) ps.setBytes(i + 1, (byte[]) o);
            else ps.setString(i + 1, String.valueOf(o));
        }
    }
}
