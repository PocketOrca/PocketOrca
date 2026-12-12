import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;

import com.dawoer.npullm.memo.FactLogic;
import com.dawoer.npullm.memo.FactStore;
import com.dawoer.npullm.rag.ChatStore;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;

/**
 * BC-3：FactStore golden 录制器。读同一份场景脚本（scenarios/factstore.json），
 * 用旧 Java 实现真跑（sqlite-jdbc + android shim），把每步结果钉成 JSON。
 *
 * 用法：ProbeFactStore <scenario.json> <out.json> <workDir>
 *
 * 说明：本探针只碰 DB（files 传 null，不触发 记忆.md 双写，也没有迁移标记副作用）——
 * 文件层由 MemoStore 探针单独覆盖。
 */
public final class ProbeFactStore {

    private static final String COLS = "id,ent,pred,val,ts,alias,kind,tags,src,src_ref,trust,"
            + "superseded,pending,conflict_of,created,updated,last_hit,hits,deleted,deleted_at";

    public static void main(String[] args) throws Exception {
        String scenarioPath = args[0];
        String outPath = args[1];
        File work = new File(args.length > 2 ? args[2] : "build/probe-factstore");
        deleteTree(work);
        work.mkdirs();

        JSONObject sc = new JSONObject(new String(Files.readAllBytes(Paths.get(scenarioPath)), StandardCharsets.UTF_8));
        long now = sc.getLong("now");

        Context ctx = new Context(work);
        MemoStoreInst.reset();

        JSONArray steps = sc.getJSONArray("steps");
        List<String> outSteps = new ArrayList<String>();
        int idx = 0;
        for (int i = 0; i < steps.length(); i++) {
            JSONObject st = steps.getJSONObject(i);
            String op = st.getString("op");
            FactStore fs = new FactStore(ctx, null);
            JSONArray rows = new JSONArray();
            StringBuilder extra = new StringBuilder();
            String lastError = "";

            try {
                switch (op) {
                    case "put":
                        fs.put(st.getString("ent"), st.getString("pred"), st.getString("val"),
                                st.optString("alias", ""), st.optString("kind", "fact"),
                                st.optString("src", "chat"), st.optString("srcRef", ""),
                                st.optDouble("trust", 0.9), st.optLong("ts", 0), now);
                        break;
                    case "resident":
                        for (FactLogic.Row r : fs.resident(now, st.optInt("max", 6))) rows.put(FactLogic.line(r));
                        break;
                    case "search":
                        for (com.dawoer.npullm.memo.Recall.Hit h : fs.search(st.getString("q"), now, st.optInt("limit", 4))) {
                            rows.put(FactLogic.line(h.row, h.exact ? "确" : "可能"));
                        }
                        break;
                    case "like":
                        for (FactLogic.Row r : fs.like(st.getString("q"), st.optInt("limit", 8))) rows.put(FactLogic.line(r));
                        break;
                    case "markHitsActive": {
                        List<String> ids = new ArrayList<String>();
                        for (FactLogic.Row r : fs.activeRows()) ids.add(r.id);
                        extra.append("marked=").append(fs.markHits(ids, now));
                        break;
                    }
                    case "decay":
                        extra.append("decayed=").append(fs.decay(st.optLong("nowMs", now)));
                        break;
                    case "restore":
                        extra.append("id=").append(fs.restore(st.getString("ent"), st.getString("pred"), now));
                        break;
                    case "saveFromMd": {
                        JSONObject r = fs.saveFromMd(st.getString("text"), now);
                        extra.append(sanitize(r.toString()));
                        break;
                    }
                    case "migrateLegacy":
                        extra.append(sanitize(fs.migrateLegacy(st.getString("text"), now).toString()));
                        break;
                    case "reparseLegacy":
                        extra.append(sanitize(fs.reparseLegacy(st.getString("text"), now).toString()));
                        break;
                    case "dedupePending":
                        extra.append("removed=").append(fs.dedupePending());
                        break;
                    case "tombstoneActive": {
                        List<FactLogic.Row> act = fs.activeRows();
                        int k = st.optInt("index", 0);
                        extra.append("ok=").append(k < act.size() && fs.tombstone(act.get(k).id));
                        break;
                    }
                    case "purge":
                        extra.append("purged=").append(fs.purge(st.optInt("days", 7)));
                        break;
                    case "updatedSince":
                        for (FactLogic.Row r : fs.updatedSince(st.optLong("startMs", 0))) rows.put(FactLogic.line(r));
                        break;
                    case "supersededRows":
                        for (FactLogic.Row r : fs.supersededRows(st.optInt("max", 100))) rows.put(FactLogic.line(r));
                        break;
                    case "rowsJson":
                        extra.append(sanitize(fs.rowsJson(st.optInt("limit", 50))));
                        break;
                    case "stats":
                        extra.append(sanitize(fs.stats().toString()));
                        break;
                    case "dump":
                        break;
                    default:
                        throw new IllegalArgumentException("unknown op " + op);
                }
                lastError = fs.lastError();
            } catch (Throwable t) {
                lastError = "THROW:" + t.getClass().getSimpleName() + ":" + t.getMessage();
            }

            // 每步都整表 dump（全部列、按 id），等价性证明不依赖单一路径
            SQLiteDatabase d = ChatStore.get(ctx).getWritableDatabase();
            Cursor c = d.rawQuery("SELECT " + COLS + " FROM facts ORDER BY id", null);
            JSONArray table = new JSONArray();
            while (c.moveToNext()) {
                StringBuilder sb = new StringBuilder();
                for (int k = 0; k < c.getColumnCount(); k++) {
                    if (k > 0) sb.append('|');
                    String v = c.isNull(k) ? "\u0000NULL" : c.getString(k);
                    sb.append(v.replace("|", "\\|").replace("\n", "\\n"));
                }
                table.put(sb.toString());
            }
            c.close();

            JSONObject o = new JSONObject();
            o.put("i", idx++);
            o.put("op", op);
            o.put("lastError", sanitize(lastError));
            o.put("extra", extra.toString());
            o.put("rows", rows);
            o.put("table", table);
            outSteps.add(o.toString());
        }

        JSONObject out = new JSONObject();
        out.put("now", now);
        out.put("steps", new JSONArray(outSteps));
        Files.write(Paths.get(outPath), out.toString(2).getBytes(StandardCharsets.UTF_8));
        System.out.println("factstore golden written: " + outPath + " steps=" + outSteps.size());
    }

    /** 反射清 ChatStore 进程级单例，避免跨探针复用旧 DB 句柄（BC-1a 踩过）。 */
    static final class MemoStoreInst {
        static void reset() {
            try {
                java.lang.reflect.Field f = ChatStore.class.getDeclaredField("inst");
                f.setAccessible(true);
                f.set(null, null);
            } catch (Throwable ignore) {
            }
        }
    }

    private static String sanitize(String s) {
        return s == null ? "" : s.replace("\r", " ").replace("\n", " ");
    }

    private static void deleteTree(File f) {
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) deleteTree(k);
        f.delete();
    }
}
