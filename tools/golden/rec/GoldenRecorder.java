import android.content.Context;
import android.content.SharedPreferences;

import com.dawoer.npullm.memo.FactStore;
import com.dawoer.npullm.memo.InjectLogic;
import com.dawoer.npullm.memo.MemoLogic;
import com.dawoer.npullm.memo.MemoPort;
import com.dawoer.npullm.memo.MemoStore;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;

/**
 * BC-1：golden 录制器。用「旧 Java 源码 + android shim」在 JVM 上跑真实注入链，
 * 把结果钉成 JSON，作为新 KMP 实现「平移等价」的字节基准。
 *
 * 用法：GoldenRecorder <outDir> <nowMs>
 * 时间必须在命令行给死：golden 里写进 now，回放时新代码用同一个 now，才可字节比对。
 */
public final class GoldenRecorder {

    private static final long DAY = 24L * 3600 * 1000;

    public static void main(String[] args) throws Exception {
        File outDir = new File(args.length > 0 ? args[0] : "tools/golden/out");
        long now = args.length > 1 ? Long.parseLong(args[1]) : 1797000000000L;
        outDir.mkdirs();

        record(outDir, now, "hit_resident", true, true, "妈妈生日是哪天",
                "你是小王的对象助手，称呼我老板。\n回答简短。",
                rows(now, "妈妈", "生日", "三月十二", 0.9, 30),
                rows(now, "老婆", "生日", "五月一日", 0.8, 90),
                rows(now, "我", "城市", "杭州", 0.95, 2),
                rows(now, "妈妈", "手机", "13800138000", 0.7, 12));

        record(outDir, now, "no_hit", true, true, "今天天气怎么样",
                "你是小王的对象助手，称呼我老板。",
                rows(now, "我", "城市", "杭州", 0.95, 2));

        record(outDir, now, "inject_off", false, true, "妈妈生日是哪天",
                "你是小王的对象助手，称呼我老板。",
                rows(now, "妈妈", "生日", "三月十二", 0.9, 30));

        record(outDir, now, "facts_off", true, false, "妈妈生日是哪天",
                "你是小王的对象助手，称呼我老板。",
                rows(now, "妈妈", "生日", "三月十二", 0.9, 30));

        record(outDir, now, "empty_setting", true, true, "我住哪",
                "",
                rows(now, "我", "城市", "杭州", 0.95, 2));

        System.out.println("golden written to " + outDir.getAbsolutePath());
    }

    /** ChatStore/MemoStore 都是进程级静态单例：每个 case 必须清空，否则库与开关跨 case 泄漏。 */
    private static void resetStaticSingletons() throws Exception {
        for (String[] target : new String[][]{
                {"com.dawoer.npullm.rag.ChatStore", "inst"},
                {"com.dawoer.npullm.memo.MemoStore", "sShared"},
        }) {
            java.lang.reflect.Field f = Class.forName(target[0]).getDeclaredField(target[1]);
            f.setAccessible(true);
            Object old = f.get(null);
            if (old instanceof AutoCloseable) {
                try { ((AutoCloseable) old).close(); } catch (Throwable ignore) { }
            }
            f.set(null, null);
        }
    }

    /** 一行 fixture：实体、谓词、值、信任、几天前。 */
    private static String[] rows(long now, String ent, String pred, String val, double trust, int daysAgo) {
        return new String[]{ent, pred, val, String.valueOf(trust), String.valueOf(daysAgo)};
    }

    private static void record(File outDir, long now, String name,
                               boolean injectOn, boolean factsOn, String query,
                               String setting, String[]... facts) throws Exception {
        File base = Files.createTempDirectory("golden-" + name).toFile();
        Context ctx = new Context(base);
        SharedPreferences prefs = ctx.getSharedPreferences("MainActivity", Context.MODE_PRIVATE);
        prefs.edit().putBoolean("memoInject", injectOn).putBoolean("memoFacts", factsOn).apply();
        resetStaticSingletons();
        MemoStore.bindPrefs(prefs);

        MemoStore store = new MemoStore(ctx);
        store.writeAtomic(MemoStore.SETTING, setting);

        FactStore fs = store.facts();
        JSONArray fixture = new JSONArray();
        for (String[] r : facts) {
            long ts = now - Long.parseLong(r[4]) * DAY;
            fs.put(r[0], r[1], r[2], "", "fact", "user", "",
                    Double.parseDouble(r[3]), ts, now);
            JSONObject o = new JSONObject();
            o.put("ent", r[0]);
            o.put("pred", r[1]);
            o.put("val", r[2]);
            o.put("trust", Double.parseDouble(r[3]));
            o.put("ts", ts);
            fixture.put(o);
        }

        MemoPort port = new MemoPort(store);
        JSONArray msgs = new JSONArray();
        JSONObject user = new JSONObject();
        user.put("role", "user");
        user.put("content", query);
        msgs.put(user);

        port.inject(msgs);

        // BC-2b：把块组装的「输入」一并落盘，Kotlin 侧才能只重放 InjectLogic+MemoLogic
        // （Recall/FactStore 未平移前不参与对拍）。today 从旧块里抽，旧 buildFor 用的是真实时钟。
        String block = port.frozenBlock();
        String settingNow = store.read(MemoStore.SETTING).trim();
        List<String> hits = port.frozenHits();
        List<String> resident = store.residentLines(hits);
        int ver = store.blockVersion();
        String today = "";
        int ti = block.indexOf("[今天] ");
        if (ti >= 0) {
            int te = block.indexOf('\n', ti);
            today = block.substring(ti, te < 0 ? block.length() : te);
        }
        // 自检：用落盘输入重建块，若与旧端口产出不等，说明输入没抓全 / 语义有副作用
        if (block.length() > 0) {
            MemoLogic.Block re = MemoLogic.build(settingNow, null, resident, hits, ver, today);
            if (!block.equals(re.text)) {
                System.out.println("WARN " + name + " rebuild mismatch: golden=" + block.length()
                        + " rebuilt=" + re.text.length());
            }
        }

        JSONObject golden = new JSONObject();
        golden.put("case", name);
        golden.put("now", now);
        golden.put("window", 2048);
        golden.put("injectOn", injectOn);
        golden.put("factsOn", factsOn);
        golden.put("setting", setting);
        golden.put("settingTrimmed", settingNow);
        golden.put("query", query);
        golden.put("fixture", fixture);
        golden.put("messages", msgs);
        golden.put("block", block);
        golden.put("hits", new JSONArray(hits));
        golden.put("resident", new JSONArray(resident));
        golden.put("ver", ver);
        golden.put("today", today);
        golden.put("s0", store.s0Text());
        golden.put("messagesStr", msgs.toString());
        golden.put("blockVersion", store.blockVersion());
        golden.put("s0Md5", md5(InjectLogic.S0));
        golden.put("messagesMd5", md5(msgs.toString()));

        File f = new File(outDir, name + ".json");
        FileOutputStream out = new FileOutputStream(f);
        try {
            out.write(golden.toString(2).getBytes(StandardCharsets.UTF_8));
            out.write('\n');
            out.flush();
            out.getFD().sync();
        } finally {
            out.close();
        }
        System.out.println(name + " -> " + f.getName()
                + " msgs=" + msgs.length() + " blockLen=" + port.frozenBlock().length()
                + " md5=" + golden.getString("messagesMd5"));
    }

    private static String md5(String s) throws Exception {
        MessageDigest md = MessageDigest.getInstance("MD5");
        byte[] d = md.digest(s.getBytes(StandardCharsets.UTF_8));
        StringBuilder sb = new StringBuilder();
        for (byte b : d) sb.append(String.format("%02x", b));
        return sb.toString();
    }
}
