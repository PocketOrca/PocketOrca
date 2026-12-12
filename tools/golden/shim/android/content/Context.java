package android.content;

import java.io.File;
import java.util.HashMap;
import java.util.Map;

/** JVM shim：Context。只提供旧 memo/rag 代码真正用到的四个入口。 */
public class Context {

    public static final int MODE_PRIVATE = 0;

    private final File filesDir;
    private final Map<String, SharedPreferences> prefs = new HashMap<String, SharedPreferences>();

    public Context(File filesDir) {
        this.filesDir = filesDir;
        File db = new File(filesDir, "databases");
        if (!db.exists()) db.mkdirs();
    }

    public Context getApplicationContext() { return this; }

    public File getFilesDir() { return filesDir; }

    public File getDatabasePath(String name) { return new File(new File(filesDir, "databases"), name); }

    public synchronized SharedPreferences getSharedPreferences(String name, int mode) {
        SharedPreferences p = prefs.get(name);
        if (p == null) {
            p = new SharedPreferences();
            prefs.put(name, p);
        }
        return p;
    }

    public String getPackageName() { return "com.pocketorca.bot"; }
}
