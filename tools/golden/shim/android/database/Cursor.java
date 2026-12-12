package android.database;

import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * JVM shim：Cursor。查询时一次性物化（行数一般极小），因此 getCount 可靠、
 * 可反复 moveToFirst/moveToNext，与 Android Cursor 的只进语义兼容（只进是子集）。
 */
public final class Cursor {

    private final List<String> columns = new ArrayList<String>();
    private final Map<String, Integer> index = new HashMap<String, Integer>();
    private final List<Object[]> rows = new ArrayList<Object[]>();
    private int pos = -1;
    private boolean closed = false;

    public Cursor(ResultSet rs) {
        try {
            ResultSetMetaData md = rs.getMetaData();
            int n = md.getColumnCount();
            for (int i = 1; i <= n; i++) {
                String name = md.getColumnLabel(i);
                if (name == null) name = md.getColumnName(i);
                columns.add(name);
                index.put(name, i - 1);
            }
            while (rs.next()) {
                Object[] row = new Object[n];
                for (int i = 1; i <= n; i++) row[i - 1] = rs.getObject(i);
                rows.add(row);
            }
        } catch (Exception e) {
            throw new RuntimeException("shim cursor: " + e, e);
        }
    }

    public int getCount() { return rows.size(); }
    public int getPosition() { return pos; }

    public boolean moveToFirst() { pos = 0; return !rows.isEmpty(); }
    public boolean moveToNext() { if (pos + 1 < rows.size()) { pos++; return true; } pos = rows.size(); return false; }
    public boolean moveToPrevious() { if (pos - 1 >= 0) { pos--; return true; } pos = -1; return false; }
    public boolean moveToLast() { pos = rows.size() - 1; return !rows.isEmpty(); }
    public boolean moveToPosition(int p) { pos = p; return pos >= 0 && pos < rows.size(); }
    public boolean isBeforeFirst() { return pos < 0 && !rows.isEmpty(); }
    public boolean isAfterLast() { return pos >= rows.size() && !rows.isEmpty(); }
    public boolean isFirst() { return pos == 0 && !rows.isEmpty(); }
    public boolean isLast() { return !rows.isEmpty() && pos == rows.size() - 1; }
    public void moveToFirstOrThrow() { if (!moveToFirst()) throw new RuntimeException("empty cursor"); }

    public int getColumnIndex(String name) {
        Integer i = index.get(name);
        return i == null ? -1 : i;
    }

    public int getColumnIndexOrThrow(String name) {
        int i = getColumnIndex(name);
        if (i < 0) throw new IllegalArgumentException("no column " + name);
        return i;
    }

    public String getColumnName(int i) { return columns.get(i); }
    public String[] getColumnNames() { return columns.toArray(new String[0]); }
    public int getColumnCount() { return columns.size(); }

    private Object v(int i) { return rows.get(pos)[i]; }

    public boolean isNull(int i) { return v(i) == null; }

    public String getString(int i) {
        Object o = v(i);
        return o == null ? null : String.valueOf(o);
    }

    public long getLong(int i) {
        Object o = v(i);
        if (o == null) return 0L;
        if (o instanceof Number) return ((Number) o).longValue();
        try { return Long.parseLong(String.valueOf(o)); } catch (Throwable t) { return 0L; }
    }

    public int getInt(int i) { return (int) getLong(i); }
    public short getShort(int i) { return (short) getLong(i); }

    public double getDouble(int i) {
        Object o = v(i);
        if (o == null) return 0.0;
        if (o instanceof Number) return ((Number) o).doubleValue();
        try { return Double.parseDouble(String.valueOf(o)); } catch (Throwable t) { return 0.0; }
    }

    public float getFloat(int i) { return (float) getDouble(i); }
    public byte[] getBlob(int i) { return (byte[]) v(i); }

    public void close() { closed = true; }
    public boolean isClosed() { return closed; }
}
