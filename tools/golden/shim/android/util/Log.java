package android.util;

/** JVM shim：旧 LLM 侧代码里的 android.util.Log。只做丢弃，不改变任何逻辑分支。 */
public final class Log {
    public static int d(String tag, String msg) { return 0; }
    public static int i(String tag, String msg) { return 0; }
    public static int w(String tag, String msg) { return 0; }
    public static int e(String tag, String msg) { return 0; }
    public static int v(String tag, String msg) { return 0; }
    public static int w(String tag, String msg, Throwable t) { return 0; }
    public static int e(String tag, String msg, Throwable t) { return 0; }
    public static int i(String tag, String msg, Throwable t) { return 0; }
}
