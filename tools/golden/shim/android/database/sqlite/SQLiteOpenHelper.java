package android.database.sqlite;

import android.content.Context;

import java.io.File;
import java.sql.Connection;
import java.sql.DriverManager;

/** JVM shim：SQLiteOpenHelper。首次打开走 onCreate，旧文件按 PRAGMA user_version 走 onUpgrade。 */
public abstract class SQLiteOpenHelper {

    static {
        try {
            Class.forName("org.sqlite.JDBC");
        } catch (Throwable ignore) {
            // 没有驱动时让 getWritableDatabase 报出真实错误
        }
    }

    private final Context ctx;
    private final String name;
    private final int version;
    private SQLiteDatabase db;

    public SQLiteOpenHelper(Context c, String name, SQLiteDatabase.CursorFactory f, int version) {
        this.ctx = c;
        this.name = name;
        this.version = version;
    }

    public String getDatabaseName() { return name; }

    public synchronized SQLiteDatabase getWritableDatabase() {
        if (db != null) return db;
        File f = ctx.getDatabasePath(name);
        File parent = f.getParentFile();
        if (parent != null && !parent.exists()) parent.mkdirs();
        boolean fresh = !f.exists();
        try {
            Connection c = DriverManager.getConnection("jdbc:sqlite:" + f.getAbsolutePath());
            db = new SQLiteDatabase(c);
        } catch (Exception e) {
            throw new RuntimeException("open " + f + " :: " + e.getMessage(), e);
        }
        if (fresh) {
            onCreate(db);
            db.setVersion(version);
        } else {
            int old = db.getVersion();
            if (old < version) onUpgrade(db, old, version);
            if (old != version) db.setVersion(version);
        }
        return db;
    }

    public synchronized SQLiteDatabase getReadableDatabase() { return getWritableDatabase(); }

    public synchronized void close() {
        if (db != null) {
            db.close();
            db = null;
        }
    }

    public void onConfigure(SQLiteDatabase db) { }

    public abstract void onCreate(SQLiteDatabase db);

    public abstract void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion);
}
