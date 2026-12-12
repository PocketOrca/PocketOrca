import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;

import com.dawoer.npullm.memo.MemoStore;
import com.dawoer.npullm.rag.ChatStore;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Pattern;

/**
 * BC-3b：MemoStore golden 录制器（988 行文件层全平的对拍基准）。
 *
 * 用法：ProbeMemoStore <scenario.json> <out.json> <workDir>
 *
 * 每步 dump：lastError + 返回值 + **文件树（归一化后 sha/长度）** + **facts 全表 20 列**。
 * 归一化：13 位毫秒时间戳 → &lt;ts&gt;（旧实现用 System.currentTimeMillis 不可注入的地方）。
 */
public final class ProbeMemoStore {

    private static final String COLS = "id,ent,pred,val,ts,alias,kind,tags,src,src_ref,trust,"
            + "superseded,pending,conflict_of,created,updated,last_hit,hits,deleted,deleted_at";
    private static final Pattern TS = Pattern.compile("\\b\\d{13}\\b");
    private static final String[] KNOWN = {
        "设定.md", "system.md", "记忆.md", "today.md", "archival.md", "proposals.md", "deleted.md",
        "version", "facts-v5.done.md", "facts-v6b.reparse.done.md",
        "soul.md", "user.md", "memory.md",
        "设定.md.bak", "system.md.bak", "记忆.md.bak", "proposals.md.bak", "deleted.md.bak",
        "soul.md.bak", "user.md.bak", "memory.md.bak", "memory.md.tmp",
    };

    public static void main(String[] args) throws Exception {
        String scenarioPath = args[0];
        String outPath = args[1];
        File work = new File(args.length > 2 ? args[2] : "build/probe-memostore");
        deleteTree(work);
        work.mkdirs();

        // 钉死时区：TZ 环境变量在 fork 的 JVM 里不一定生效（BC-3b 实测踩到，日期差一天）
        java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("Asia/Shanghai"));
        JSONObject sc = new JSONObject(new String(Files.readAllBytes(Paths.get(scenarioPath)), StandardCharsets.UTF_8));
        Context ctx = new Context(work);
        resetChatStore();
        // 旧实现里 prefs 默认全 true；显式绑定，避免 static 残留
        SharedPreferences prefs = ctx.getSharedPreferences("MainActivity", Context.MODE_PRIVATE);
        MemoStore.bindPrefs(prefs);

        MemoStore ms = new MemoStore(ctx);

        JSONArray steps = sc.getJSONArray("steps");
        List<String> outSteps = new ArrayList<String>();
        int idx = 0;
        for (int i = 0; i < steps.length(); i++) {
            JSONObject st = steps.getJSONObject(i);
            String op = st.getString("op");
            String out = "";
            try {
                switch (op) {
                    case "setFlag":
                        prefs.edit().putBoolean(st.getString("key"), st.getBoolean("value")).commit();
                        break;
                    case "write":
                        out = String.valueOf(ms.writeAtomic(st.getString("name"), st.getString("content")));
                        break;
                    case "read":
                        out = ms.read(st.getString("name"));
                        break;
                    case "s0Text":
                        out = ms.s0Text();
                        break;
                    case "versionFor":
                        out = String.valueOf(ms.versionFor(st.getString("content")));
                        break;
                    case "buildFor": {
                        com.dawoer.npullm.memo.MemoLogic.Block b = ms.buildFor(st.getString("q"));
                        // 旧 Block 无 toString（默认 Object 身份串），这里按字段序列化，语义可比
                        if (b == null) {
                            out = "null";
                        } else {
                            JSONObject bo = new JSONObject();
                            bo.put("text", b.text);
                            bo.put("tokens", b.tokens);
                            bo.put("hits", b.hits);
                            bo.put("truncated", b.truncated);
                            bo.put("skipped", b.skipped);
                            out = bo.toString();
                        }
                        break;
                    }
                    case "hitLinesFor":
                        out = new JSONArray(ms.hitLinesFor(st.getString("q"))).toString();
                        break;
                    case "residentLines":
                        out = new JSONArray(ms.residentLines(null)).toString();
                        break;
                    case "noteInject": {
                        com.dawoer.npullm.memo.MemoLogic.Block b = ms.buildFor("我住哪");
                        ms.noteInject(b, st.getInt("ver"));
                        out = "tok=" + ms.injectTokens() + " ver=" + ms.injectVersion() + " at=" + (ms.injectAt() > 0);
                        break;
                    }
                    case "bumpSession":
                        out = String.valueOf(ms.bumpSession());
                        break;
                    case "blockVersion":
                        out = String.valueOf(ms.blockVersion());
                        break;
                    case "fileListJson":
                        out = ms.fileListJson().toString();
                        break;
                    case "fileGet":
                        out = ms.fileGet(st.getString("name")).toString();
                        break;
                    case "fileSave":
                        out = ms.fileSave(st.getString("name"), st.getString("text"), st.optString("sha", null)).toString();
                        break;
                    case "fileRevert":
                        out = ms.fileRevert(st.getString("name")).toString();
                        break;
                    case "considerRule":
                        out = String.valueOf(ms.considerRule(st.getString("text")));
                        break;
                    case "addProposals": {
                        JSONArray a = st.getJSONArray("lines");
                        List<String> ls = new ArrayList<String>();
                        for (int k = 0; k < a.length(); k++) ls.add(a.getString(k));
                        out = String.valueOf(ms.addProposals(ls));
                        break;
                    }
                    case "listJson":
                        out = ms.listJson().toString();
                        break;
                    case "acceptProposal":
                        out = String.valueOf(ms.acceptProposal(st.getInt("index")));
                        break;
                    case "ignoreProposal":
                        out = String.valueOf(ms.ignoreProposal(st.getInt("index")));
                        break;
                    case "deleteEntry":
                        out = String.valueOf(ms.deleteEntry(st.getInt("index")));
                        break;
                    case "undoLastDelete":
                        out = String.valueOf(ms.undoLastDelete());
                        break;
                    case "purgeDeleted":
                        out = String.valueOf(ms.purgeDeleted());
                        break;
                    case "lifecycleDecay":
                        out = String.valueOf(ms.lifecycleDecay());
                        break;
                    case "prefixTokens":
                        out = String.valueOf(ms.prefixTokens());
                        break;
                    case "rawEntries":
                        out = new JSONArray(ms.rawEntries()).toString();
                        break;
                    case "saveUserNote":
                        out = String.valueOf(ms.saveUserNote(st.getString("text")));
                        break;
                    case "dump":
                        break;
                    default:
                        throw new IllegalArgumentException("unknown op " + op);
                }
            } catch (Throwable t) {
                out = "THROW:" + t.getClass().getSimpleName() + ":" + t.getMessage();
            }

            JSONObject o = new JSONObject();
            o.put("i", idx++);
            o.put("op", op);
            o.put("lastError", sanitize(ms.lastError()));
            o.put("out", sanitize(out));
            o.put("files", dumpFiles(work));
            o.put("facts", dumpFacts(ctx));
            outSteps.add(o.toString());
        }

        JSONObject out = new JSONObject();
        out.put("now", sc.getLong("now"));
        out.put("steps", new JSONArray(outSteps));
        Files.write(Paths.get(outPath), out.toString(2).getBytes(StandardCharsets.UTF_8));
        System.out.println("memostore golden written: " + outPath + " steps=" + outSteps.size());
    }

    /** 文件树：只取已知文件（含 .bak/.tmp），内容归一化后取长度与 sha。 */
    private static JSONArray dumpFiles(File dir) throws Exception {
        JSONArray arr = new JSONArray();
        List<String> names = new ArrayList<String>(Arrays.asList(KNOWN));
        File memoDir = new File(dir, "memo");
        File[] actual = memoDir.listFiles();
        if (actual != null) {
            for (File f : actual) if (!names.contains(f.getName())) names.add(f.getName());
        }
        names.sort(String::compareTo);
        for (String n : names) {
            File f = new File(memoDir, n);
            if (!f.exists()) {
                arr.put(n + "|missing");
                continue;
            }
            String text = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
            String norm = TS.matcher(text).replaceAll("<ts>");
            arr.put(n + "|" + norm.length() + "|" + sha256(norm));
        }
        return arr;
    }

    private static JSONArray dumpFacts(Context ctx) {
        JSONArray arr = new JSONArray();
        SQLiteDatabase d = ChatStore.get(ctx).getWritableDatabase();
        Cursor c = d.rawQuery("SELECT " + COLS + " FROM facts ORDER BY id", null);
        while (c.moveToNext()) {
            StringBuilder sb = new StringBuilder();
            for (int k = 0; k < c.getColumnCount(); k++) {
                if (k > 0) sb.append('|');
                String v = c.isNull(k) ? "\u0000NULL" : c.getString(k);
                sb.append(TS.matcher(v.replace("|", "\\|").replace("\n", "\\n")).replaceAll("<ts>"));
            }
            arr.put(sb.toString());
        }
        c.close();
        return arr;
    }

    private static String sha256(String s) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        byte[] dg = md.digest(s.getBytes(StandardCharsets.UTF_8));
        StringBuilder sb = new StringBuilder();
        for (byte b : dg) sb.append(String.format("%02x", b));
        return sb.toString();
    }

    static void resetChatStore() {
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
