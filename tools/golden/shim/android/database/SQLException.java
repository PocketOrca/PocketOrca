package android.database;

/** JVM shim：android.database.SQLException（老代码 insertOrThrow 签名里声明）。 */
public class SQLException extends RuntimeException {
    public SQLException() { super(); }
    public SQLException(String msg) { super(msg); }
}
