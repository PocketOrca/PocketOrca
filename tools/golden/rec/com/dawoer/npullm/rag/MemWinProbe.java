package com.dawoer.npullm.rag;

import com.dawoer.npullm.rag.MemoryWindows.Turn;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * BC-2f 对拍录制器：旧 MemoryWindows（纯逻辑，仅依赖 ChatStore.MAIN_CID）。
 * header 只喂 ts>0（ts<=0 走真实时钟，不可回放；该分支不参与 golden）。
 */
public final class MemWinProbe {

    public static void main(String[] args) throws Exception {
        File outDir = new File(args.length > 0 ? args[0] : "tools/golden/out");
        outDir.mkdirs();
        JSONArray a = new JSONArray();

        a.put(c("consts").put("out", MemoryWindows.MAX_CHARS + "|" + ChatStore.MAIN_CID));

        /* header */
        a.put(c("header").put("ts", 1796546332961L).put("role", "user").put("out", MemoryWindows.header(1796546332961L, "user")));
        a.put(c("header").put("ts", 1797037200000L).put("role", "assistant").put("out", MemoryWindows.header(1797037200000L, "assistant")));
        a.put(c("header").put("ts", 0L).put("role", "user").put("note", "ts=0 走真实时钟，只校验格式不比对").put("out", ""));

        /* build：空 / 全空白 / 单条 / 多会话 / 超长拆分 / maxChars<200 回退 */
        buildCase(a, "null", null, 700);
        buildCase(a, "空列表", new ArrayList<Turn>(), 700);
        buildCase(a, "全空白内容", turns(t(1, null, "user", "   ", 1796546332961L)), 700);
        buildCase(a, "单条", turns(t(7, "main", "user", "你好", 1796546332961L)), 700);
        buildCase(a, "两条同会话", turns(
                t(1, "main", "user", "第一条消息", 1796546332961L),
                t(2, "main", "assistant", "第二条回复", 1796546399000L)), 700);
        buildCase(a, "多会话交错", turns(
                t(1, "main", "user", "主线一", 1796546332961L),
                t(2, "work", "user", "工作线一", 1796546340000L),
                t(3, "main", "assistant", "主线二", 1796546400000L),
                t(4, "work", "assistant", "工作线二", 1796546460000L)), 700);
        buildCase(a, "cid 空串归 main", turns(
                t(1, "", "user", "空 cid", 1796546332961L),
                t(2, null, "user", "null cid", 1796546340000L)), 700);
        buildCase(a, "role null 归 user", turns(t(1, "main", null, "角色缺省", 1796546332961L)), 700);
        buildCase(a, "内容首尾空白被裁", turns(t(1, "main", "user", "  两侧空白  \n", 1796546332961L)), 700);
        buildCase(a, "超 700 拆分", turns(
                t(1, "main", "user", rep('甲', 400), 1796546332961L),
                t(2, "main", "assistant", rep('乙', 400), 1796546400000L),
                t(3, "main", "user", rep('丙', 400), 1796546460000L)), 700);
        buildCase(a, "maxChars<200 回退 700", turns(
                t(1, "main", "user", rep('甲', 400), 1796546332961L),
                t(2, "main", "assistant", rep('乙', 400), 1796546400000L)), 100);
        buildCase(a, "恰好等于 maxChars 不拆", boundaryTurns(), 700);

        File f = new File(outDir, "memwin.json");
        try (FileOutputStream fo = new FileOutputStream(f)) {
            fo.write(a.toString(2).getBytes(StandardCharsets.UTF_8));
        }
        System.out.println("memwin golden (" + a.length() + " cases) -> " + f.getAbsolutePath());
    }

    /** 两条消息，第一条行长度正好让 buf+line == maxChars（不拆），加一条必然溢出（拆）。 */
    static List<Turn> boundaryTurns() {
        List<Turn> l = new ArrayList<>();
        // header 固定 22 字符（[yyyy-MM-dd HH:mm user] 为 24 含空格？交给运行时算：
        // 用一条 0 长内容校准开销，再用差值构造恰好边界）
        String h1 = MemoryWindows.header(1796546332961L, "user");
        String h2 = MemoryWindows.header(1796546400000L, "user");
        int off1 = h1.length() + 1;          // + "\n"
        int off2 = h2.length() + 1;
        l.add(new Turn(1, "main", "user", rep('甲', 700 - off1), 1796546332961L));      // buf = 700 恰好
        l.add(new Turn(2, "main", "user", rep('乙', 700 - off2 + 1), 1796546400000L));  // 必然溢出
        return l;
    }

    static JSONObject c(String call) {
        return new JSONObject().put("call", call);
    }

    static Turn t(long id, String cid, String role, String content, long ts) {
        return new Turn(id, cid, role, content, ts);
    }

    static List<Turn> turns(Turn... ts) {
        List<Turn> l = new ArrayList<>();
        for (Turn t : ts) l.add(t);
        return l;
    }

    static void buildCase(JSONArray a, String note, List<Turn> turns, int maxChars) {
        List<MemoryWindows.Win> wins = MemoryWindows.build(turns, maxChars);
        JSONArray arr = new JSONArray();
        for (MemoryWindows.Win w : wins) {
            arr.put(new JSONObject().put("rel", w.rel).put("text", w.text).put("ts", w.ts));
        }
        JSONArray in = new JSONArray();
        if (turns != null) {
            for (Turn t : turns) {
                in.put(new JSONObject().put("id", t.id).put("cid", t.cid).put("role", t.role)
                        .put("content", t.content).put("ts", t.ts));
            }
        }
        a.put(c("build").put("note", note).put("maxChars", maxChars)
                .put("turns", turns == null ? JSONObject.NULL : in).put("out", arr));
    }

    static String rep(char ch, int n) {
        StringBuilder sb = new StringBuilder(n);
        for (int i = 0; i < n; i++) sb.append(ch);
        return sb.toString();
    }
}
