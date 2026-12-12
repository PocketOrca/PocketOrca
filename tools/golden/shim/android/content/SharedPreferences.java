package android.content;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/** JVM shim：SharedPreferences。内存实现；apply/commit 都立即生效（golden 不跨重启）。 */
public final class SharedPreferences {

    private final Map<String, Object> values = new HashMap<String, Object>();

    public String getString(String key, String def) {
        Object v = values.get(key);
        return v == null ? def : String.valueOf(v);
    }

    public boolean getBoolean(String key, boolean def) {
        Object v = values.get(key);
        return v == null ? def : (Boolean) v;
    }

    public int getInt(String key, int def) {
        Object v = values.get(key);
        return v == null ? def : ((Number) v).intValue();
    }

    public long getLong(String key, long def) {
        Object v = values.get(key);
        return v == null ? def : ((Number) v).longValue();
    }

    public float getFloat(String key, float def) {
        Object v = values.get(key);
        return v == null ? def : ((Number) v).floatValue();
    }

    public Set<String> keySet() { return new HashSet<String>(values.keySet()); }
    public boolean contains(String key) { return values.containsKey(key); }

    public Editor edit() { return new Editor(); }

    public final class Editor {
        private final Map<String, Object> pending = new HashMap<String, Object>();
        private final Set<String> removes = new HashSet<String>();

        public Editor putString(String k, String v) { pending.put(k, v); return this; }
        public Editor putBoolean(String k, boolean v) { pending.put(k, v); return this; }
        public Editor putInt(String k, int v) { pending.put(k, v); return this; }
        public Editor putLong(String k, long v) { pending.put(k, v); return this; }
        public Editor putFloat(String k, float v) { pending.put(k, v); return this; }
        public Editor remove(String k) { removes.add(k); return this; }
        public Editor clear() { removes.addAll(values.keySet()); return this; }

        public boolean commit() { apply(); return true; }

        public void apply() {
            for (String k : removes) values.remove(k);
            values.putAll(pending);
        }
    }
}
