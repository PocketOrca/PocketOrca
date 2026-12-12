package android.content;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/** JVM shim：ContentValues。语义与 Android 一致（LinkedHashMap，getAs* 按类型转换）。 */
public final class ContentValues {

    private final LinkedHashMap<String, Object> map = new LinkedHashMap<String, Object>();

    public void put(String key, String value) { map.put(key, value); }
    public void put(String key, Long value) { map.put(key, value); }
    public void put(String key, Integer value) { map.put(key, value); }
    public void put(String key, Double value) { map.put(key, value); }
    public void put(String key, Float value) { map.put(key, value); }
    public void put(String key, Boolean value) { map.put(key, value); }
    public void put(String key, byte[] value) { map.put(key, value); }
    public void putNull(String key) { map.put(key, null); }

    public boolean containsKey(String key) { return map.containsKey(key); }
    public int size() { return map.size(); }
    public void remove(String key) { map.remove(key); }
    public Set<String> keySet() { return map.keySet(); }
    public Object get(String key) { return map.get(key); }
    public Map<String, Object> valueSet() { return map; }

    public String getAsString(String key) {
        Object v = map.get(key);
        return v == null ? null : String.valueOf(v);
    }

    public Long getAsLong(String key) {
        Object v = map.get(key);
        if (v == null) return null;
        if (v instanceof Number) return ((Number) v).longValue();
        try { return Long.parseLong(String.valueOf(v)); } catch (Throwable t) { return null; }
    }

    public Integer getAsInteger(String key) {
        Long v = getAsLong(key);
        return v == null ? null : v.intValue();
    }

    public Double getAsDouble(String key) {
        Object v = map.get(key);
        if (v == null) return null;
        if (v instanceof Number) return ((Number) v).doubleValue();
        try { return Double.parseDouble(String.valueOf(v)); } catch (Throwable t) { return null; }
    }

    public Boolean getAsBoolean(String key) {
        Object v = map.get(key);
        if (v == null) return null;
        if (v instanceof Boolean) return (Boolean) v;
        if (v instanceof Number) return ((Number) v).longValue() != 0L;
        return Boolean.parseBoolean(String.valueOf(v));
    }
}
