import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;

import com.dawoer.npullm.rag.ChatStore;
import com.dawoer.npullm.rag.MemoryWindows;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;

/**
 * BC-3c：ChatStore golden 录制器。读 scenarios/chatstore.json，用旧 Java 实现真跑
 * （sqlite-jdbc + android shim），每步钉 ret/rows/out + msg/seg 整表 dump。
 *
 * 用法：ProbeChatStore <scenario.json> <out.json> <workDir>
 */
public final class ProbeChatStore {

    private static final String MSG_COLS = "id,cid,role,content,ts,seg,branch_of,stale,n_tok,n_ms,f_ms";
    private static final String SEG_COLS = "id,cid,started_ts,model,engine,ctx,maxtok,caps";

    public static void main(String[] args) throws Exception {
        String scenarioPath = args[0];
        String outPath = args[1];
        File work = new File(args.length > 2 ? args[2] : "build/probe-chatstore");
        deleteTree(work);
        work.mkdirs();

        JSONObject sc = new JSONObject(new String(Files.readAllBytes(Paths.get(scenarioPath)), StandardCharsets.UTF_8));
        Context ctx = new Context(work);
        resetInst();

        ChatStore cs = ChatStore.get(ctx);
        JSONArray steps = sc.getJSONArray("steps");
        List<String> outSteps = new ArrayList<String>();

        for (int i = 0; i < steps.length(); i++) {
            JSONObject st = steps.getJSONObject(i);
            String op = st.getString("op");
            JSONArray rows = new JSONArray();
            String ret = "";
            String out = "";

            try {
                switch (op) {
                    case "segStart":
                        ret = String.valueOf(cs.segStart(strOrNull(st, "cid"), strOrNull(st, "info")));
                        break;
                    case "append":
                        ret = String.valueOf(cs.append(
                                strOrNull(st, "cid"), strOrNull(st, "role"), strOrNull(st, "content"),
                                st.getLong("ts"), st.optLong("seg", 0), st.optLong("branchOf", 0)));
                        break;
                    case "setStats":
                        ret = String.valueOf(cs.setStats(st.getLong("id"), st.optInt("nTok", 0),
                                st.optInt("nMs", 0), st.optInt("fMs", 0)));
                        break;
                    case "updateContent":
                        ret = String.valueOf(cs.updateContent(st.getLong("id"), strOrNull(st, "content")));
                        break;
                    case "markStale":
                        ret = String.valueOf(cs.markStale(strOrNull(st, "cid"), st.getLong("seg"),
                                st.optLong("afterId", 0)));
                        break;
                    case "markStaleOne":
                        ret = String.valueOf(cs.markStaleOne(st.getLong("id")));
                        break;
                    case "all":
                        for (MemoryWindows.Turn t : cs.all()) rows.put(turn(t));
                        break;
                    case "recent":
                        for (MemoryWindows.Turn t : cs.recent(strOrNull(st, "cid"), st.optInt("limit", 0)))
                            rows.put(turn(t));
                        break;
                    case "historyJson":
                        out = cs.historyJson(strOrNull(st, "cid"), st.optInt("limit", 0));
                        break;
                    case "page":
                        out = cs.page(strOrNull(st, "cid"), st.optLong("beforeId", 0), st.optInt("limit", 0));
                        break;
                    case "windowAround":
                        out = cs.windowAround(strOrNull(st, "cid"), st.optLong("anchor", 0),
                                st.optInt("before", 0), st.optInt("after", 0));
                        break;
                    case "search":
                        out = cs.search(strOrNull(st, "q"), st.optInt("limit", 0));
                        break;
                    case "latestSeg":
                        ret = String.valueOf(cs.latestSeg(strOrNull(st, "cid")));
                        break;
                    case "segList":
                        out = cs.segList(strOrNull(st, "cid"));
                        break;
                    case "count":
                        ret = String.valueOf(cs.count());
                        break;
                    case "clearAll":
                        ret = String.valueOf(cs.clearAll());
                        break;
                    case "dump":
                        break;
                    default:
                        throw new IllegalArgumentException("unknown op " + op);
                }
            } catch (Throwable t) {
                ret = "THROW:" + t.getClass().getSimpleName() + ":" + t.getMessage();
            }

            JSONObject o = new JSONObject();
            o.put("i", i);
            o.put("op", op);
            o.put("ret", sanitize(ret));
            o.put("out", sanitize(out));
            o.put("rows", rows);
            o.put("msg", dump(cs, "msg", MSG_COLS));
            o.put("seg", dump(cs, "seg", SEG_COLS));
            outSteps.add(o.toString());
        }

        JSONObject out = new JSONObject();
        out.put("steps", new JSONArray(outSteps));
        Files.write(Paths.get(outPath), out.toString(2).getBytes(StandardCharsets.UTF_8));
        System.out.println("chatstore golden written: " + outPath + " steps=" + outSteps.size());
    }

    private static String strOrNull(JSONObject st, String k) {
        if (!st.has(k)) return null;
        return st.isNull(k) ? null : st.optString(k, null);
    }

    private static String turn(MemoryWindows.Turn t) {
        return t.id + "|" + t.cid + "|" + t.role + "|" + t.content + "|" + t.ts;
    }

    private static JSONArray dump(ChatStore cs, String table, String cols) {
        JSONArray out = new JSONArray();
        SQLiteDatabase d = cs.getWritableDatabase();
        Cursor c = d.rawQuery("SELECT " + cols + " FROM " + table + " ORDER BY id", null);
        while (c.moveToNext()) {
            StringBuilder sb = new StringBuilder();
            for (int k = 0; k < c.getColumnCount(); k++) {
                if (k > 0) sb.append('|');
                String v = c.isNull(k) ? "\u0000NULL" : c.getString(k);
                sb.append(v.replace("|", "\\|").replace("\n", "\\n"));
            }
            out.put(sb.toString());
        }
        c.close();
        return out;
    }

    private static void resetInst() {
        try {
            java.lang.reflect.Field f = ChatStore.class.getDeclaredField("inst");
            f.setAccessible(true);
            f.set(null, null);
        } catch (Throwable ignore) {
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
