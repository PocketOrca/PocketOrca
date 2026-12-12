package com.dawoer.npullm.memo;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * BC-2b 对拍录制器：直接跑旧 Java 纯逻辑（Norm/FactLogic/MemoLogic/InjectLogic，零 android 依赖），
 * 把「调用 + 输入 + 输出」逐条落 JSON。Kotlin 侧逐条重放比对，任何一条不等即红。
 *
 * 约定：每个 case 都有 "call" 与 "out"；"out" 一律是字符串（结构化结果用 org.json 的 toString）。
 * 多参数按语义键存（in/max/query/line/msgs/...），不玩位置参数。
 *
 * 运行：-Duser.timezone=Asia/Shanghai -Dfile.encoding=UTF-8
 */
public final class LogicProbe {

    static final long NOW = 1797037200000L;

    public static void main(String[] args) throws Exception {
        File outDir = new File(args.length > 0 ? args[0] : "tools/golden/out");
        outDir.mkdirs();
        write(new File(outDir, "inject.json"), injectCases());
        write(new File(outDir, "memologic.json"), memoCases());
        write(new File(outDir, "factlogic.json"), factCases());
        write(new File(outDir, "recall.json"), recallCases());
        System.out.println("logic goldens written to " + outDir.getAbsolutePath());
    }

    /* ================= InjectLogic ================= */

    static JSONArray injectCases() throws Exception {
        JSONArray a = new JSONArray();
        String s0 = InjectLogic.S0;
        String custom = "你是老板的私人助理。\n只回答要点。";

        a.put(c("s0Md5").put("out", md5(s0)));
        a.put(c("todayLine").put("ms", 1796546332961L).put("out", InjectLogic.todayLine(1796546332961L)));

        a.put(c("isBlockText").put("in", s0).put("out", s(InjectLogic.isBlockText(s0))));
        a.put(c("isBlockText").put("in", "<memo v=3>\n[今天] 2026-12-12\n</memo>").put("out", s(InjectLogic.isBlockText("<memo v=3>\n[今天] 2026-12-12\n</memo>"))));
        a.put(c("isBlockText").put("in", "  <memo v=1>x</memo>  ").put("out", s(InjectLogic.isBlockText("  <memo v=1>x</memo>  "))));
        a.put(c("isBlockText").put("in", "<memo v=1> no close").put("out", s(InjectLogic.isBlockText("<memo v=1> no close"))));
        a.put(c("isBlockText").put("in", "<memo v=").put("out", s(InjectLogic.isBlockText("<memo v="))));
        a.put(c("isBlockText").put("in", JSONObject.NULL).put("out", s(InjectLogic.isBlockText(null))));

        // strip
        a.put(c("stripS0").put("c", "硬约束\n\n" + s0).put("out", InjectLogic.stripS0("硬约束\n\n" + s0)));
        a.put(c("stripS0").put("c", "硬约束\n\n" + s0 + "\n\n").put("out", InjectLogic.stripS0("硬约束\n\n" + s0 + "\n\n")));
        a.put(c("stripS0").put("c", "只有硬约束").put("out", InjectLogic.stripS0("只有硬约束")));
        a.put(c("stripS0").put("c", JSONObject.NULL).put("out", InjectLogic.stripS0(null)));
        a.put(c("stripPrev").put("c", "硬约束\n\n" + custom).put("prev", custom).put("out", n(InjectLogic.stripPrev("硬约束\n\n" + custom, custom))));
        a.put(c("stripPrev").put("c", "硬约束\n\n" + custom).put("prev", "别的文案").put("out", n(InjectLogic.stripPrev("硬约束\n\n" + custom, "别的文案"))));
        a.put(c("stripPrev").put("c", JSONObject.NULL).put("prev", JSONObject.NULL).put("out", n(InjectLogic.stripPrev(null, null))));
        a.put(c("stripTail").put("c", "前文\n\n" + s0).put("s0", s0).put("out", n(InjectLogic.stripTail("前文\n\n" + s0, s0))));

        // hasSystem / hasS0
        a.put(c("hasSystem").put("msgs", m()).put("out", s(InjectLogic.hasSystem(m()))));
        a.put(c("hasSystem").put("msgs", m("user", "你好")).put("out", s(InjectLogic.hasSystem(m("user", "你好")))));
        a.put(c("hasS0").put("s0", s0).put("msgs", m("system", s0, "user", "你好")).put("out", s(InjectLogic.hasS0(m("system", s0, "user", "你好"), s0))));
        a.put(c("hasS0").put("s0", s0).put("msgs", m("system", "随意", "user", "你好")).put("out", s(InjectLogic.hasS0(m("system", "随意", "user", "你好"), s0))));
        a.put(c("hasS0").put("s0", custom).put("msgs", m("system", custom)).put("out", s(InjectLogic.hasS0(m("system", custom), custom))));

        // ensureSystem：每个 case 的输入必须是「调用前」快照（JSONArray 会被就地改写）
        JSONArray e1 = m("user", "你好");
        JSONArray e1In = copy(e1);
        int e1r1 = InjectLogic.ensureSystem(e1, s0);
        a.put(c("ensureSystem").put("s0", s0).put("prev", JSONObject.NULL).put("msgs", e1In).put("ret", e1r1).put("out", e1.toString()));
        JSONArray e1In2 = copy(e1);
        int e1r2 = InjectLogic.ensureSystem(e1, s0);
        a.put(c("ensureSystem").put("s0", s0).put("prev", JSONObject.NULL).put("msgs", e1In2).put("ret", e1r2).put("out", e1.toString()));

        JSONArray e2 = m("system", "工具档硬约束", "user", "你好");
        JSONArray e2In = copy(e2);
        int e2r = InjectLogic.ensureSystem(e2, s0);
        a.put(c("ensureSystem").put("s0", s0).put("prev", JSONObject.NULL).put("msgs", e2In).put("ret", e2r).put("out", e2.toString()));
        JSONArray e2In2 = copy(e2);
        int e2r2 = InjectLogic.ensureSystem(e2, s0);
        a.put(c("ensureSystem").put("s0", s0).put("prev", JSONObject.NULL).put("msgs", e2In2).put("ret", e2r2).put("out", e2.toString()));

        // 自定义文案 → 新文案（带 prev 收敛）
        JSONArray e3 = m("system", "旧硬约束\n\n" + custom, "user", "你好");
        JSONArray e3In = copy(e3);
        int e3r = InjectLogic.ensureSystem(e3, s0, custom);
        a.put(c("ensureSystem").put("s0", s0).put("prev", custom).put("msgs", e3In).put("ret", e3r).put("out", e3.toString()));
        // 再跑一次必须 0
        JSONArray e3In2 = copy(e3);
        int e3r2 = InjectLogic.ensureSystem(e3, s0, custom);
        a.put(c("ensureSystem").put("s0", s0).put("prev", custom).put("msgs", e3In2).put("ret", e3r2).put("out", e3.toString()));
        // 旧默认 S0 → 新文案：S0_HEAD 剥离
        JSONArray e4 = m("system", "工具档硬约束\n\n" + s0, "user", "你好");
        JSONArray e4In = copy(e4);
        int e4r = InjectLogic.ensureSystem(e4, custom, null);
        a.put(c("ensureSystem").put("s0", custom).put("prev", JSONObject.NULL).put("msgs", e4In).put("ret", e4r).put("out", e4.toString()));
        // 空 s0 / null
        JSONArray e5 = m("user", "x");
        JSONArray e5In = copy(e5);
        int e5r = InjectLogic.ensureSystem(e5, "");
        a.put(c("ensureSystem").put("s0", "").put("prev", JSONObject.NULL).put("msgs", e5In).put("ret", e5r).put("out", e5.toString()));
        a.put(c("ensureSystem").put("s0", JSONObject.NULL).put("prev", JSONObject.NULL).put("msgs", JSONObject.NULL).put("ret", InjectLogic.ensureSystem(null, null, null)).put("out", "null"));

        // blockIndex / hasBlock
        String blk = MemoLogic.build("设定A", "", Arrays.asList("- [确] 2026-03-12 妈妈 生日 三月十二"), 7, "[今天] 2026-12-06").text;
        a.put(c("blockIndex").put("msgs", m("system", s0, "user", "q")).put("out", String.valueOf(InjectLogic.blockIndex(m("system", s0, "user", "q")))));
        a.put(c("blockIndex").put("msgs", m("system", s0, "user", blk, "user", "q")).put("out", String.valueOf(InjectLogic.blockIndex(m("system", s0, "user", blk, "user", "q")))));
        a.put(c("hasBlock").put("msgs", m("user", blk)).put("out", s(InjectLogic.hasBlock(m("user", blk)))));

        // ensureBlock
        JSONArray b1 = m("user", "第一问");
        JSONArray b1In = copy(b1);
        int b1r = InjectLogic.ensureBlock(b1, blk);
        a.put(c("ensureBlock").put("block", blk).put("msgs", b1In).put("ret", b1r).put("out", b1.toString()));
        JSONArray b1In2 = copy(b1);
        int b1r2 = InjectLogic.ensureBlock(b1, blk);
        a.put(c("ensureBlock").put("block", blk).put("msgs", b1In2).put("ret", b1r2).put("out", b1.toString()));

        JSONArray b2 = m("system", "硬约束", "user", "第一问", "assistant", "答", "user", "第二问");
        JSONArray b2In = copy(b2);
        int b2r = InjectLogic.ensureBlock(b2, blk);
        a.put(c("ensureBlock").put("block", blk).put("msgs", b2In).put("ret", b2r).put("out", b2.toString()));
        JSONArray b2In2 = copy(b2);
        int b2r2 = InjectLogic.ensureBlock(b2, blk.replace("设定A", "设定B"));
        a.put(c("ensureBlock").put("block", blk.replace("设定A", "设定B")).put("msgs", b2In2).put("ret", b2r2).put("out", b2.toString()));

        JSONArray b3 = m("system", "硬约束", "assistant", "答");
        JSONArray b3In = copy(b3);
        int b3r = InjectLogic.ensureBlock(b3, blk);
        a.put(c("ensureBlock").put("block", blk).put("msgs", b3In).put("ret", b3r).put("out", b3.toString()));

        // 旧版块拼在 system 里 → 原位替换并归一 role=user
        JSONArray b4 = m("system", "硬约束\n\n" + blk, "user", "问");
        JSONArray b4In = copy(b4);
        int b4r = InjectLogic.ensureBlock(b4, blk);
        a.put(c("ensureBlock").put("block", blk).put("msgs", b4In).put("ret", b4r).put("out", b4.toString()));

        // removeBlock / removeAll
        JSONArray r1 = m("system", "硬约束", "user", blk, "user", "问");
        InjectLogic.removeBlock(r1);
        a.put(c("removeBlock").put("msgs", m("system", "硬约束", "user", blk, "user", "问")).put("out", r1.toString()));

        JSONArray r2 = m("system", "硬约束\n\n" + blk);
        InjectLogic.removeBlock(r2);
        a.put(c("removeBlock").put("msgs", m("system", "硬约束\n\n" + blk)).put("out", r2.toString()));

        JSONArray r3 = m("system", blk);
        InjectLogic.removeBlock(r3);
        a.put(c("removeBlock").put("msgs", m("system", blk)).put("out", r3.toString()));

        JSONArray r4 = m("system", "硬约束\n\n" + s0, "user", blk, "user", "问");
        InjectLogic.removeAll(r4, s0, null);
        a.put(c("removeAll").put("s0", s0).put("prev", JSONObject.NULL).put("msgs", m("system", "硬约束\n\n" + s0, "user", blk, "user", "问")).put("out", r4.toString()));

        JSONArray r5 = m("system", s0, "user", "问");
        InjectLogic.removeAll(r5, s0, null);
        a.put(c("removeAll").put("s0", s0).put("prev", JSONObject.NULL).put("msgs", m("system", s0, "user", "问")).put("out", r5.toString()));

        // needRefresh 矩阵
        List<String> oldHits = Arrays.asList("- [确] A");
        List<String> sameHits = Arrays.asList("- [确] A");
        List<String> newHits = Arrays.asList("- [确] A", "- [确] B");
        a.put(nr("newSession", true, false, false, "q", "q", oldHits, sameHits));
        a.put(nr("writeChanged", false, true, false, "q", "q", oldHits, sameHits));
        a.put(nr("refreshNow", false, false, true, "q", "q", oldHits, sameHits));
        a.put(nr("sameQuerySameHits", false, false, false, "q", "q", oldHits, sameHits));
        a.put(nr("newQuerySameHits", false, false, false, "q1", "q2", oldHits, sameHits));
        a.put(nr("newQueryNewHits", false, false, false, "q1", "q2", oldHits, newHits));
        a.put(nr("cachedQueryNull", false, false, false, null, "q2", oldHits, sameHits));
        a.put(nr("queryNull", false, false, false, "q1", null, oldHits, sameHits));
        a.put(nr("emptyNewHits", false, false, false, "q1", "q2", oldHits, new ArrayList<String>()));
        a.put(nr("nullCachedHits", false, false, false, "q1", "q2", null, newHits));
        a.put(nr("blankNewHit", false, false, false, "q1", "q2", oldHits, Arrays.asList("", "- [确] A")));

        // fieldsFromLine
        ffl(a, "spec", "- [偏好] 12-06 我：偏好 = 了吗 (src:import)", "我：偏好 = 了吗");
        ffl(a, "ascii", "- [偏好] 12-06 我: 偏好 = 了吗 (src:import)", "我: 偏好 = 了吗");
        ffl(a, "nonSpec", "- [偏好] 12-06 我想吃火锅 (src:chat)", "我想吃火锅");
        ffl(a, "emptyBody", "- [事实] 妈妈说今年生日不过了", "");
        ffl(a, "nullLine", null, "今天天气");

        return a;
    }

    static JSONObject nr(String name, boolean ns, boolean wc, boolean rn, String cq, String q, List<String> ch, List<String> nh) {
        JSONObject o = c("needRefresh").put("name", name).put("newSession", ns).put("writeChanged", wc)
                .put("refreshNow", rn).put("cachedQuery", JSONObject.NULL).put("query", q)
                .put("cachedHits", ch == null ? JSONObject.NULL : new JSONArray(ch))
                .put("newHits", new JSONArray(nh));
        o.put("cachedQuery", cq == null ? JSONObject.NULL : cq);
        o.put("out", String.valueOf(InjectLogic.needRefresh(ns, wc, rn, cq, q, ch, nh)));
        return o;
    }

    static void ffl(JSONArray a, String name, String line, String body) {
        String[] f = InjectLogic.fieldsFromLine(line, body);
        JSONObject o = c("fieldsFromLine").put("name", name).put("line", JSONObject.NULL).put("body", body).put("out", new JSONArray(Arrays.asList(f)).toString());
        o.put("line", line == null ? JSONObject.NULL : line);
        a.put(o);
    }

    /* ================= MemoLogic ================= */

    static JSONArray memoCases() throws Exception {
        JSONArray a = new JSONArray();
        StringBuilder c100 = new StringBuilder();
        for (int i = 0; i < 100; i++) c100.append('字');
        StringBuilder big = new StringBuilder();
        for (int i = 0; i < 3000; i++) big.append('大');

        List<String> lines = Arrays.asList(
                "- [事实] 05-12 我的笔记本是 MacBook Pro (src:chat)",
                "- [偏好] 05-12 我不喜欢喝咖啡 (src:chat)",
                "- [事实] 05-12 我对花生过敏 (src:chat)",
                "- [事实] 05-12 我住在杭州西湖区 (src:chat)",
                "- [事实] 05-12 我用的是 iPhone 15 (src:chat)",
                "- [计划] 05-12 下周三去医院复查 (src:chat)");

        a.put(c("estTokens").put("in", c100.toString()).put("out", String.valueOf(MemoLogic.estTokens(c100.toString()))));
        a.put(c("estTokens").put("in", "abcdefg").put("out", String.valueOf(MemoLogic.estTokens("abcdefg"))));
        a.put(c("estTokens").put("in", "   ").put("out", String.valueOf(MemoLogic.estTokens("   "))));
        a.put(c("estTokens").put("in", JSONObject.NULL).put("out", String.valueOf(MemoLogic.estTokens(null))));
        a.put(c("estTokens").put("in", "ＡＢＣ中文").put("out", String.valueOf(MemoLogic.estTokens("ＡＢＣ中文"))));

        a.put(c("clipTokens").put("in", c100.toString()).put("max", 35).put("out", MemoLogic.clipTokens(c100.toString(), 35)));
        a.put(c("clipTokens").put("in", "中文abc混排").put("max", 3).put("out", MemoLogic.clipTokens("中文abc混排", 3)));
        a.put(c("clipTokens").put("in", "abc").put("max", 0).put("out", MemoLogic.clipTokens("abc", 0)));
        a.put(c("clipTokens").put("in", JSONObject.NULL).put("max", 5).put("out", MemoLogic.clipTokens(null, 5)));

        a.put(c("norm").put("in", "  我 \n 喜欢\t咖啡  ").put("out", MemoLogic.norm("  我 \n 喜欢\t咖啡  ")));
        a.put(c("norm").put("in", "a  b\r\nc").put("out", MemoLogic.norm("a  b\r\nc")));
        a.put(c("norm").put("in", JSONObject.NULL).put("out", MemoLogic.norm(null)));

        a.put(c("clipChars").put("in", c100.toString()).put("max", 10).put("out", MemoLogic.clipChars(c100.toString(), 10)));
        a.put(c("clipChars").put("in", JSONObject.NULL).put("max", 10).put("out", MemoLogic.clipChars(null, 10)));

        a.put(c("formatEntry").put("cat", "事实").put("mmdd", "05-12").put("text", c100.toString()).put("src", "chat")
                .put("out", MemoLogic.formatEntry("事实", "05-12", c100.toString(), "chat")));
        a.put(c("formatEntry").put("cat", JSONObject.NULL).put("mmdd", JSONObject.NULL).put("text", "我 喜欢\n咖啡").put("src", JSONObject.NULL)
                .put("out", MemoLogic.formatEntry(null, null, "我 喜欢\n咖啡", null)));
        a.put(c("formatEntry").put("cat", "偏好").put("mmdd", "").put("text", "短").put("src", "user")
                .put("out", MemoLogic.formatEntry("偏好", "", "短", "user")));

        a.put(c("entryLines").put("in", "前言\n- [事实] A\n\n  - [偏好] B  \n- [计划] C\n").put("out", new JSONArray(MemoLogic.entryLines("前言\n- [事实] A\n\n  - [偏好] B  \n- [计划] C\n")).toString()));
        a.put(c("entryLines").put("in", "\n\n").put("out", new JSONArray(MemoLogic.entryLines("\n\n")).toString()));
        a.put(c("entryLines").put("in", "").put("out", new JSONArray(MemoLogic.entryLines("")).toString()));
        a.put(c("entryLines").put("in", JSONObject.NULL).put("out", new JSONArray(MemoLogic.entryLines(null)).toString()));

        a.put(c("bigrams").put("in", "他说，你好").put("out", new JSONArray(MemoLogic.bigrams("他说，你好")).toString()));
        a.put(c("bigrams").put("in", "abc中文x文").put("out", new JSONArray(MemoLogic.bigrams("abc中文x文")).toString()));
        a.put(c("bigrams").put("in", JSONObject.NULL).put("out", new JSONArray(MemoLogic.bigrams(null)).toString()));

        a.put(c("hitScore").put("query", "我的笔记本是什么").put("line", lines.get(0)).put("out", String.valueOf(MemoLogic.hitScore("我的笔记本是什么", lines.get(0)))));
        a.put(c("hitScore").put("query", "明天天气如何").put("line", lines.get(0)).put("out", String.valueOf(MemoLogic.hitScore("明天天气如何", lines.get(0)))));
        a.put(c("hitScore").put("query", "我").put("line", lines.get(3)).put("out", String.valueOf(MemoLogic.hitScore("我", lines.get(3)))));

        for (String q : new String[]{"我的笔记本是什么", "咖啡", "花生过敏", "明天天气如何", "我"}) {
            a.put(c("rankHits").put("query", q).put("lines", new JSONArray(lines)).put("max", 5)
                    .put("out", new JSONArray(MemoLogic.rankHits(q, lines, 5)).toString()));
        }
        a.put(c("rankHits").put("query", "我").put("lines", new JSONArray(lines)).put("max", 2)
                .put("out", new JSONArray(MemoLogic.rankHits("我", lines, 2)).toString()));
        a.put(c("rankHits").put("query", JSONObject.NULL).put("lines", new JSONArray(lines)).put("max", 5)
                .put("out", new JSONArray(MemoLogic.rankHits(null, lines, 5)).toString()));

        a.put(c("similarity").put("a", "我用的是 iPhone 15").put("b", "我用的是 iPhone 15 Pro").put("out", String.valueOf(MemoLogic.similarity("我用的是 iPhone 15", "我用的是 iPhone 15 Pro"))));
        a.put(c("similarity").put("a", "abc").put("b", "xyz").put("out", String.valueOf(MemoLogic.similarity("abc", "xyz"))));
        a.put(c("similarity").put("a", "同句").put("b", "同句").put("out", String.valueOf(MemoLogic.similarity("同句", "同句"))));
        a.put(c("similarity").put("a", JSONObject.NULL).put("b", JSONObject.NULL).put("out", String.valueOf(MemoLogic.similarity(null, null))));

        String md1 = "- [事实] 05-12 我用的是 iPhone 15 (src:chat)\n";
        a.put(c("bodyOf").put("in", md1).put("out", MemoLogic.bodyOf(md1)));
        a.put(c("bodyOf").put("in", "- [事实] 05-12 我 说 (src:import) 然后呢").put("out", MemoLogic.bodyOf("- [事实] 05-12 我 说 (src:import) 然后呢")));
        a.put(c("bodyOf").put("in", "没有前缀 (src:x)尾").put("out", MemoLogic.bodyOf("没有前缀 (src:x)尾")));
        a.put(c("bodyOf").put("in", JSONObject.NULL).put("out", MemoLogic.bodyOf(null)));

        a.put(c("appendOrMerge").put("md", md1).put("line", "- [事实] 05-13 我用的是 iPhone 15 Pro (src:chat)")
                .put("out", MemoLogic.appendOrMerge(md1, "- [事实] 05-13 我用的是 iPhone 15 Pro (src:chat)")));
        a.put(c("appendOrMerge").put("md", md1).put("line", "- [事实] 05-13 我不喝咖啡 (src:chat)")
                .put("out", MemoLogic.appendOrMerge(md1, "- [事实] 05-13 我不喝咖啡 (src:chat)")));
        a.put(c("appendOrMerge").put("md", "").put("line", "- [事实] 05-13 新条目 (src:user)")
                .put("out", MemoLogic.appendOrMerge("", "- [事实] 05-13 新条目 (src:user)")));
        a.put(c("appendOrMerge").put("md", "前言\n- [事实] 05-12 我用的是 iPhone 15 (src:chat)\n尾注\n").put("line", "- [事实] 05-12 我用的是 iPhone 15 (src:chat)")
                .put("out", MemoLogic.appendOrMerge("前言\n- [事实] 05-12 我用的是 iPhone 15 (src:chat)\n尾注\n", "- [事实] 05-12 我用的是 iPhone 15 (src:chat)")));

        a.put(c("removeEntry").put("md", md1).put("index", 0).put("out", String.valueOf(MemoLogic.removeEntry(md1, 0))));
        a.put(c("removeEntry").put("md", md1).put("index", 9).put("out", String.valueOf(MemoLogic.removeEntry(md1, 9))));
        a.put(c("removeEntry").put("md", "a\n- [事实] x\nb\n- [偏好] y\n").put("index", 1).put("out", String.valueOf(MemoLogic.removeEntry("a\n- [事实] x\nb\n- [偏好] y\n", 1))));
        a.put(c("removeEntry").put("md", JSONObject.NULL).put("index", 0).put("out", String.valueOf(MemoLogic.removeEntry(null, 0))));

        a.put(c("entryAt").put("md", "a\n- [事实] x\nb\n- [偏好] y\n").put("index", 1).put("out", String.valueOf(MemoLogic.entryAt("a\n- [事实] x\nb\n- [偏好] y\n", 1))));
        a.put(c("entryAt").put("md", md1).put("index", 3).put("out", String.valueOf(MemoLogic.entryAt(md1, 3))));

        a.put(c("replaceEntry").put("md", "a\n  - [事实] x\n").put("index", 0).put("line", "- [偏好] 改 (src:user)")
                .put("out", String.valueOf(MemoLogic.replaceEntry("a\n  - [事实] x\n", 0, "- [偏好] 改 (src:user)"))));
        a.put(c("replaceEntry").put("md", md1).put("index", 5).put("line", "- [偏好] 改 (src:user)").put("out", String.valueOf(MemoLogic.replaceEntry(md1, 5, "- [偏好] 改 (src:user)"))));

        a.put(c("spliceBlock").put("content", "前文\n\n<memo v=2>\n旧\n</memo>").put("block", "<memo v=3>\n新\n</memo>")
                .put("out", MemoLogic.spliceBlock("前文\n\n<memo v=2>\n旧\n</memo>", "<memo v=3>\n新\n</memo>")));
        a.put(c("spliceBlock").put("content", "前文\n\n<memo v=2>\n旧\n</memo>\n\n后文").put("block", "")
                .put("out", MemoLogic.spliceBlock("前文\n\n<memo v=2>\n旧\n</memo>\n\n后文", "")));
        a.put(c("spliceBlock").put("content", "前文").put("block", "<memo v=3>\n新\n</memo>")
                .put("out", MemoLogic.spliceBlock("前文", "<memo v=3>\n新\n</memo>")));
        a.put(c("spliceBlock").put("content", "<memo v=9>\n没有闭合").put("block", "<memo v=3>\n新\n</memo>")
                .put("out", MemoLogic.spliceBlock("<memo v=9>\n没有闭合", "<memo v=3>\n新\n</memo>")));
        a.put(c("spliceBlock").put("content", JSONObject.NULL).put("block", JSONObject.NULL).put("out", MemoLogic.spliceBlock(null, null)));

        a.put(c("sentenceWith").put("text", "第一句。第二句有咖啡！第三句").put("word", "咖啡").put("out", n(MemoLogic.sentenceWith("第一句。第二句有咖啡！第三句", "咖啡"))));
        a.put(c("sentenceWith").put("text", "a;b?c!d").put("word", "c").put("out", n(MemoLogic.sentenceWith("a;b?c!d", "c"))));
        a.put(c("sentenceWith").put("text", "没有命中").put("word", "咖啡").put("out", n(MemoLogic.sentenceWith("没有命中", "咖啡"))));
        a.put(c("sentenceWith").put("text", JSONObject.NULL).put("word", "x").put("out", n(MemoLogic.sentenceWith(null, "x"))));
        a.put(c("sentenceWith").put("text", "x").put("word", "").put("out", n(MemoLogic.sentenceWith("x", ""))));

        String[] rules = {
                "记住我下周三要去医院复查", "以后回答简短一点", "我习惯晚上十点后不看手机", "别忘了我对花生过敏",
                "我的生日是5月3日", "我叫张伟", "我住在杭州", "提醒我明天交房租", "今天天气怎么样",
                "帮我写个python函数", "我是工程师", "叫我小王吧", "请记住：我的邮箱是 a@b.com", ""
        };
        for (String r : rules) {
            MemoLogic.Rule rule = MemoLogic.extractRule(r);
            JSONObject o = c("extractRule").put("in", r);
            o.put("out", rule == null ? "null" : new JSONArray(Arrays.asList(rule.category, rule.text, String.valueOf(rule.lowConfidence))).toString());
            a.put(o);
        }

        // lastUserText / hasBlock / applyBlock / removeBlock
        a.put(c("lastUserText").put("msgs", m("system", "s", "user", "第一", "assistant", "答", "user", "最后")).put("out", MemoLogic.lastUserText(m("system", "s", "user", "第一", "assistant", "答", "user", "最后"))));
        a.put(c("lastUserText").put("msgs", m("assistant", "答")).put("out", MemoLogic.lastUserText(m("assistant", "答"))));
        a.put(c("hasBlock").put("msgs", m("user", "<memo v=1>x</memo>")).put("out", s(MemoLogic.hasBlock(m("user", "<memo v=1>x</memo>")))));

        String blk = MemoLogic.build("你是助手。", "", lines.subList(0, 1), 5).text;
        JSONArray ab1 = m("user", "我的笔记本是什么");
        JSONArray ab1In = copy(ab1);
        MemoLogic.applyBlock(ab1, blk);
        MemoLogic.applyBlock(ab1, blk);
        a.put(c("applyBlock").put("block", blk).put("msgs", m("user", "我的笔记本是什么")).put("out", ab1.toString()));

        JSONArray ab2 = m("system", "用户自己的系统提示词");
        JSONArray ab2In = copy(ab2);
        MemoLogic.applyBlock(ab2, blk);
        a.put(c("applyBlock").put("block", blk).put("msgs", m("system", "用户自己的系统提示词")).put("out", ab2.toString()));

        JSONArray rb = m("system", blk);
        JSONArray rbIn = copy(rb);
        MemoLogic.removeBlock(rb);
        a.put(c("removeBlock").put("msgs", m("system", blk)).put("out", rb.toString()));

        // build 矩阵
        a.put(buildCase("build3", "你是助手。", "我在杭州做嵌入式。", null, lines.subList(0, 1), 3, null));
        a.put(buildCase("build3_noHits", "你是助手。", "我在杭州做嵌入式。", null, null, 3, null));
        a.put(buildCase("build4_today", "设定A", "", null, Arrays.asList("- [确] 2026-03-12 妈妈 生日 三月十二"), 7, "[今天] 2026-12-06"));
        a.put(buildCase("build6_resident", "你是小王的对象助手。\n回答简短。", null,
                Arrays.asList("- [确] 12-10 我：城市 = 杭州 (src:user)"), lines.subList(0, 3), 1, "[今天] 2026-12-12"));
        a.put(buildCase("hugeSoul", big.toString(), "用户", null, null, 1, null));
        a.put(buildCase("userClip", "设定", big.toString(), null, null, 1, null));
        a.put(buildCase("hitClip", "设定", "", null, Arrays.asList(big.toString()), 1, null));
        a.put(buildCase("residentClip", "设定", "", Arrays.asList(big.toString(), "- [确] 第二条"), null, 1, null));
        a.put(buildCase("tooManyHits", "设定", "", null, Arrays.asList("a", "b", "c", "d", "e", "f", "g"), 2, null));
        a.put(buildCase("blankHits", "设定", "", null, Arrays.asList("", "  ", "- [确] x"), 2, null));
        a.put(buildCase("fullwidth", "　设定　", " 用户 ", null, Arrays.asList("　命中　"), 4, "[今天] 2026-12-12"));
        a.put(buildCase("emptyAll", null, null, null, null, 1, null));

        return a;
    }

    static JSONObject buildCase(String name, String soul, String user, List<String> resident, List<String> hits, int ver, String today) {
        MemoLogic.Block b = MemoLogic.build(soul, user, resident, hits, ver, today);
        return c("build").put("name", name).put("soul", JSONObject.NULL).put("user", JSONObject.NULL).put("version", ver).put("today", JSONObject.NULL)
                .put("resident", resident == null ? JSONObject.NULL : new JSONArray(resident))
                .put("hits", hits == null ? JSONObject.NULL : new JSONArray(hits))
                .put("soul", soul == null ? JSONObject.NULL : soul)
                .put("user", user == null ? JSONObject.NULL : user)
                .put("today", today == null ? JSONObject.NULL : today)
                .put("out", blockJson(b).toString());
    }

    static JSONObject blockJson(MemoLogic.Block b) {
        JSONObject o = new JSONObject();
        o.put("text", b.text);
        o.put("tokens", b.tokens);
        o.put("hits", b.hits);
        o.put("truncated", b.truncated);
        o.put("skipped", b.skipped);
        return o;
    }

    /* ================= FactLogic ================= */

    static JSONArray factCases() throws Exception {
        JSONArray a = new JSONArray();
        String[] parseLines = {
                "- [事实] 12-06 妈妈：生日 = 三月十二 (src:chat)",
                "- [偏好] 12-06 我: 偏好 = 了吗 (src:import)",
                "- [事实] 妈妈：生日 = 三月十二",
                "- [事实] 12-06 我 说 (src:import) 然后呢",
                "随便写一句不是条目",
                "- [事实] 12-06 缺等号",
                "- [事实] 12-06 ：生日 = 三月十二",
                "- [事实] 12-06 妈妈：生日 = ",
                "- [事实] 12-06 妈妈：生日 = 三月十二 (src:user) 追加",
                "  - [习惯] 12-06 我：作息 = 早睡  ",
                "- [偏好]　12-06　我：偏好 = 全角空格",
        };
        for (String l : parseLines) {
            a.put(c("parse").put("in", l).put("out", entryJson(FactLogic.parse(l)).toString()));
        }

        a.put(c("parseAll").put("in", "- [事实] 12-06 妈妈：生日 = 三月十二 (src:chat)\n\n前言\n- [偏好] 12-06 我：偏好 = 简洁 (src:user)\n")
                .put("out", entriesJson(FactLogic.parseAll("- [事实] 12-06 妈妈：生日 = 三月十二 (src:chat)\n\n前言\n- [偏好] 12-06 我：偏好 = 简洁 (src:user)\n")).toString()));

        String[] cats = {"事实", "偏好", "习惯", "身份", "备注", "pref", "habit", "profile", "note", "其它", ""};
        for (String cat : cats) {
            a.put(c("kindOf").put("in", cat).put("out", FactLogic.kindOf(cat)));
        }
        String[] kinds = {"fact", "pref", "habit", "profile", "note", "other", ""};
        for (String k : kinds) {
            a.put(c("catOf").put("in", k).put("out", FactLogic.catOf(k)));
        }

        String[] catLines = {"- [偏好] 12-06 我：偏好 = 简洁", "x[错误]y", "no bracket]", "- [  习惯  ] z", "", null};
        for (String l : catLines) {
            a.put(c("catOfLine").put("in", JSONObject.NULL).put("out", FactLogic.catOfLine(l)).put("in", l == null ? JSONObject.NULL : l));
        }

        // line
        FactLogic.Row r1 = row("妈妈", "生日", "三月十二", "fact", "user", 0.9, 0);
        a.put(c("line").put("row", rowJson(r1)).put("mark", "").put("out", FactLogic.line(r1, "")));
        FactLogic.Row r2 = row("妈妈", "生日", "三月十二", "fact", "llm", 0.65, 0);
        a.put(c("line").put("row", rowJson(r2)).put("mark", "确").put("out", FactLogic.line(r2, "确")));
        FactLogic.Row r3 = row("我", "备注", "随手记", "note", "user", 0.5, 0);
        a.put(c("line").put("row", rowJson(r3)).put("mark", "确").put("out", FactLogic.line(r3, "确")));

        List<FactLogic.Row> rows = Arrays.asList(r1, r2, r3);
        a.put(c("render").put("rows", rowsJson(rows)).put("out", FactLogic.render(rows)));

        a.put(c("decide").put("old", "三月十二").put("new", "三月十二 ").put("src", "user").put("out", FactLogic.decide("三月十二", "三月十二 ", "user")));
        a.put(c("decide").put("old", "三月十二").put("new", "三月十三").put("src", "user").put("out", FactLogic.decide("三月十二", "三月十三", "user")));
        a.put(c("decide").put("old", "三月十二").put("new", "三月十三").put("src", "import").put("out", FactLogic.decide("三月十二", "三月十三", "import")));

        a.put(c("residentScore").put("trust", 1.0).put("hits", 0).put("updated", NOW - 86400000L).put("created", 0L).put("now", NOW)
                .put("out", String.valueOf(FactLogic.residentScore(1.0, 0, NOW - 86400000L, 0, NOW))));
        a.put(c("residentScore").put("trust", 0.65).put("hits", 10).put("updated", NOW - 40L * 86400000L).put("created", NOW - 100L * 86400000L).put("now", NOW)
                .put("out", String.valueOf(FactLogic.residentScore(0.65, 10, NOW - 40L * 86400000L, NOW - 100L * 86400000L, NOW))));

        a.put(c("decayDue").put("trust", 0.65).put("hits", 0).put("updated", NOW - 60L * 86400000L).put("now", NOW)
                .put("out", s(FactLogic.decayDue(0.65, 0, NOW - 60L * 86400000L, NOW))));
        a.put(c("decayDue").put("trust", 0.65).put("hits", 0).put("updated", NOW - 60L * 86400000L + 1).put("now", NOW)
                .put("out", s(FactLogic.decayDue(0.65, 0, NOW - 60L * 86400000L + 1, NOW))));
        a.put(c("decayDue").put("trust", 1.0).put("hits", 0).put("updated", NOW - 90L * 86400000L).put("now", NOW)
                .put("out", s(FactLogic.decayDue(1.0, 0, NOW - 90L * 86400000L, NOW))));

        a.put(c("uuidV7").put("ms", 1797037200000L).put("a", 0x1234L).put("b", 0x0ABCDEF123456789L)
                .put("out", FactLogic.uuidV7(1797037200000L, 0x1234L, 0x0ABCDEF123456789L)));

        List<FactLogic.Row> current = new ArrayList<FactLogic.Row>();
        current.add(row("妈妈", "生日", "三月十二", "fact", "user", 0.9, 0));
        current.add(row("我", "城市", "杭州", "fact", "user", 0.9, 0));
        current.add(row("老婆", "生日", "五月一日", "fact", "user", 0.9, 0));
        String newMd = "- [事实] 12-06 妈妈：生日 = 三月十三 (src:user)\n"
                + "前言保留\n"
                + "- [事实] 12-06 我：咖啡 = 不加糖 (src:user)\n";
        List<FactLogic.Op> ops = FactLogic.plan(current, newMd, NOW);
        JSONArray opArr = new JSONArray();
        for (FactLogic.Op op : ops) {
            JSONObject o = new JSONObject();
            o.put("kind", op.kind);
            if (op.entry != null) o.put("entry", entryJson(op.entry));
            else o.put("entry", JSONObject.NULL);
            if (op.old != null) o.put("old", rowJson(op.old));
            else o.put("old", JSONObject.NULL);
            opArr.put(o);
        }
        a.put(c("plan").put("rows", rowsJson(current)).put("md", newMd).put("now", NOW).put("out", opArr.toString()));
        a.put(c("planSummary").put("rows", rowsJson(current)).put("md", newMd).put("now", NOW).put("out", FactLogic.planSummary(ops)));

        return a;
    }

    static FactLogic.Row row(String ent, String pred, String val, String kind, String src, double trust, long ts) {
        FactLogic.Row r = new FactLogic.Row();
        r.ent = ent;
        r.pred = pred;
        r.val = val;
        r.kind = kind;
        r.src = src;
        r.trust = trust;
        r.ts = ts;
        return r;
    }

    static JSONObject entryJson(FactLogic.Entry e) {
        JSONObject o = new JSONObject();
        o.put("cat", e.cat);
        o.put("mmdd", e.mmdd);
        o.put("ent", e.ent);
        o.put("pred", e.pred);
        o.put("val", e.val);
        o.put("src", e.src);
        o.put("raw", e.raw);
        o.put("ok", e.ok);
        return o;
    }

    static JSONArray entriesJson(List<FactLogic.Entry> es) {
        JSONArray a = new JSONArray();
        for (FactLogic.Entry e : es) a.put(entryJson(e));
        return a;
    }

    static JSONObject rowJson(FactLogic.Row r) {
        JSONObject o = new JSONObject();
        o.put("ent", r.ent);
        o.put("pred", r.pred);
        o.put("val", r.val);
        o.put("kind", r.kind);
        o.put("src", r.src);
        o.put("trust", r.trust);
        o.put("ts", r.ts);
        o.put("id", r.id);
        o.put("updated", r.updated);
        o.put("created", r.created);
        o.put("hits", r.hits);
        o.put("superseded", r.superseded);
        o.put("pending", r.pending);
        o.put("deleted", r.deleted);
        return o;
    }

    static JSONArray rowsJson(List<FactLogic.Row> rows) {
        JSONArray a = new JSONArray();
        for (FactLogic.Row r : rows) a.put(rowJson(r));
        return a;
    }

    /* ================= 工具 ================= */

    /* ================= Recall（vc233 召回管线） ================= */

    static JSONObject qJ(Recall.Q q) {
        JSONObject o = new JSONObject();
        o.put("raw", q.raw);
        o.put("terms", new JSONArray(q.terms));
        o.put("ents", new JSONArray(q.ents));
        o.put("from", q.from);
        o.put("to", q.to);
        return o;
    }

    static JSONObject rowJ(FactLogic.Row r) {
        JSONObject o = new JSONObject();
        o.put("id", r.id); o.put("ent", r.ent); o.put("pred", r.pred);
        if (r.val == null) o.put("val", JSONObject.NULL); else o.put("val", r.val);
        o.put("ts", r.ts); o.put("alias", r.alias); o.put("kind", r.kind);
        o.put("tags", r.tags); o.put("src", r.src); o.put("srcRef", r.srcRef);
        o.put("trust", r.trust); o.put("superseded", r.superseded); o.put("pending", r.pending);
        o.put("conflictOf", r.conflictOf); o.put("created", r.created); o.put("updated", r.updated);
        o.put("lastHit", r.lastHit); o.put("hits", r.hits); o.put("deleted", r.deleted);
        o.put("deletedAt", r.deletedAt);
        return o;
    }

    static FactLogic.Row rowOf(JSONObject o) {
        FactLogic.Row r = new FactLogic.Row();
        r.id = o.getString("id"); r.ent = o.getString("ent"); r.pred = o.getString("pred");
        r.val = o.isNull("val") ? null : o.getString("val");
        r.ts = o.getLong("ts"); r.alias = o.getString("alias"); r.kind = o.getString("kind");
        r.tags = o.getString("tags"); r.src = o.getString("src"); r.srcRef = o.getString("srcRef");
        r.trust = o.getDouble("trust"); r.superseded = o.getInt("superseded"); r.pending = o.getInt("pending");
        r.conflictOf = o.getString("conflictOf"); r.created = o.getLong("created"); r.updated = o.getLong("updated");
        r.lastHit = o.getLong("lastHit"); r.hits = o.getLong("hits"); r.deleted = o.getInt("deleted");
        r.deletedAt = o.getLong("deletedAt");
        return r;
    }

    static FactLogic.Row mkRow(String id, String ent, String pred, String val,
                               long ts, double trust, long updated) {
        FactLogic.Row r = new FactLogic.Row();
        r.id = id; r.ent = ent; r.pred = pred; r.val = val; r.ts = ts;
        r.trust = trust; r.updated = updated; r.created = updated;
        return r;
    }

    static JSONArray hitsOut(java.util.List<Recall.Hit> hits) {
        JSONArray a = new JSONArray();
        for (Recall.Hit h : hits) {
            JSONObject o = new JSONObject();
            o.put("id", h.row.id);
            o.put("score", h.score);
            o.put("exact", h.exact);
            a.put(o);
        }
        return a;
    }

    static JSONArray recallCases() throws Exception {
        JSONArray a = new JSONArray();
        final long NOW = LogicProbe.NOW;
        final long DAY = 86400000L;

        // ---- parse：别名/谓词/问句词/停用词 ----
        String[] qs = {
            "我妈生日是哪天", "海康威视我持仓多少股", "请问", "我的钱去哪了", "妈妈生日",
            "妈妈过生日", "我妈的電話", "老婆的爱人", "住在哪", "干什么的", "叫什么名字",
            "是什么", "", "  ", null, "昨天天气", "今天天气", "前天", "明天", "后天", "大后天",
            "上个月买的基金", "下个月", "这个月", "上星期", "下星期", "这星期",
            "上周", "本周", "这周", "下周", "上月", "本月", "下月", "去年", "今年", "明年",
            "三月十二", "12月6日", "12月6号 妈妈生日", "2026-03-12", "03-12",
            "客户B7", "客户B71", "我", "娘", "生日生日生日生日生日生日生日生日生日",
            "a b  c 123 ABC abc", "，。！是了的我", "海康威视持仓 三月十二 是什么"
        };
        for (String q : qs) {
            a.put(c("parse").put("ms", NOW).put("in", q == null ? JSONObject.NULL : q)
                    .put("out", qJ(Recall.parse(q, NOW)).toString()));
        }

        // ---- parse：8 词块上限（重复词去重后压满） ----
        {
            StringBuilder longQ = new StringBuilder("妈妈生日");
            for (int i = 0; i < 12; i++) longQ.append(" 词块").append(i);
            a.put(c("parse").put("ms", NOW).put("in", longQ.toString())
                    .put("out", qJ(Recall.parse(longQ.toString(), NOW)).toString()));
        }

        // ---- score：全词/仅实体/trust/新旧/时间窗/精确实体加成/标签/alias 命中 ----
        {
            FactLogic.Row rBirth = mkRow("f1", "妈妈", "生日", "三月十二", 0, 0.9, NOW - DAY * 30);
            FactLogic.Row rPhone = mkRow("f2", "妈妈", "手机号", "13800000000", 0, 0.9, NOW - DAY * 30);
            FactLogic.Row rTag = mkRow("f3", "妈妈", "备注", "x", 0, 0.9, NOW - DAY * 30); rTag.tags = "生日,家人";
            FactLogic.Row rAlias = mkRow("f4", "妈妈", "备注", "x", 0, 0.9, NOW - DAY * 30); rAlias.alias = "三月十二";
            FactLogic.Row rLo = mkRow("f5", "妈妈", "生日", "三月十二", 0, 0.2, NOW - DAY * 30);
            FactLogic.Row rOld = mkRow("f6", "妈妈", "生日", "三月十二", 0, 0.9, NOW - DAY * 300);
            FactLogic.Row rNull = null;
            Recall.Q qa = Recall.parse("妈妈生日", NOW);
            Recall.Q qWin = Recall.parse("上个月基金", NOW);
            FactLogic.Row rIn = mkRow("f7", "基金", "买入", "1000", qWin.from + DAY, 0.9, NOW - DAY * 3);
            FactLogic.Row rOut = mkRow("f8", "基金", "买入", "1000", qWin.from - DAY * 40, 0.9, NOW - DAY * 3);
            FactLogic.Row rB7 = mkRow("f9", "客户B7", "备注", "x", 0, 0.9, NOW - DAY);
            Recall.Q qB7 = Recall.parse("客户B7", NOW);
            Recall.Q qEmpty = Recall.parse("请问", NOW);
            FactLogic.Row[] rows = {rBirth, rPhone, rTag, rAlias, rLo, rOld, rIn, rOut, rB7};
            for (FactLogic.Row r : rows) {
                a.put(c("score").put("ms", NOW).put("row", rowJ(r)).put("q", qJ(qa).toString())
                        .put("out", String.valueOf(Recall.score(r, qa, NOW))));
            }
            a.put(c("score").put("ms", NOW).put("row", JSONObject.NULL).put("q", qJ(qa).toString())
                    .put("out", String.valueOf(Recall.score(null, qa, NOW))));
            a.put(c("score").put("ms", NOW).put("row", rowJ(rBirth)).put("q", "null")
                    .put("out", String.valueOf(Recall.score(rBirth, null, NOW))));
            a.put(c("score").put("ms", NOW).put("row", rowJ(rBirth)).put("q", qJ(qEmpty).toString())
                    .put("out", String.valueOf(Recall.score(rBirth, qEmpty, NOW))));
            a.put(c("score").put("ms", NOW).put("row", rowJ(rIn)).put("q", qJ(qWin).toString())
                    .put("out", String.valueOf(Recall.score(rIn, qWin, NOW))));
            a.put(c("score").put("ms", NOW).put("row", rowJ(rOut)).put("q", qJ(qWin).toString())
                    .put("out", String.valueOf(Recall.score(rOut, qWin, NOW))));
            a.put(c("score").put("ms", NOW).put("row", rowJ(rB7)).put("q", qJ(qB7).toString())
                    .put("out", String.valueOf(Recall.score(rB7, qB7, NOW))));
            // time words → windowStart/windowEnd（逐词钉值）
            String[] tw = {"大后天", "上个月", "下个月", "这个月", "上星期", "下星期", "这星期",
                    "今天", "昨天", "前天", "明天", "后天", "上周", "本周", "下周", "上月", "本月", "下月",
                    "去年", "今年", "明年"};
            for (String w : tw) {
                long t = Norm.isoToMs(Norm.date(w, NOW));
                a.put(c("window").put("ms", NOW).put("w", w).put("t", t)
                        .put("out", String.valueOf(Recall.windowStart(w, t)) + "," + String.valueOf(Recall.windowEnd(w, t))));
            }
        }

        // ---- rank：红线过滤/去重/上限/全不中 ----
        {
            Recall.Q qa = Recall.parse("妈妈生日", NOW);
            java.util.List<FactLogic.Row> rows = new java.util.ArrayList<>();
            rows.add(mkRow("a1", "妈妈", "生日", "三月十二", 0, 0.9, NOW - DAY * 10));
            FactLogic.Row sup = mkRow("a2", "妈妈", "生日", "三月初三", 0, 0.9, NOW); sup.superseded = 1;
            FactLogic.Row pend = mkRow("a3", "妈妈", "生日", "五月五", 0, 0.9, NOW); pend.pending = 1;
            FactLogic.Row del = mkRow("a4", "妈妈", "生日", "六月六", 0, 0.9, NOW); del.deleted = 1;
            rows.add(sup); rows.add(pend); rows.add(del);
            rows.add(mkRow("a5", "妈妈", "手机号", "139", 0, 0.5, NOW - DAY * 10));
            // 同 (ent,pred) 脏数据去重：后到的分更高必须替换，后到的分低必须保留前者
            FactLogic.Row d1 = mkRow("d1", "妈妈", "生日", "脏1", 0, 0.5, NOW - DAY * 20);
            FactLogic.Row d2 = mkRow("d2", "妈妈", "生日", "脏2高", 0, 0.95, NOW - DAY);
            FactLogic.Row d3 = mkRow("d3", "妈妈", "生日", "脏3低", 0, 0.5, NOW - DAY * 20);
            rows.add(d1); rows.add(d2); rows.add(d3);
            rows.add(mkRow("a6", "完全无关", "词", "x", 0, 0.9, NOW));
            FactLogic.Row neg = mkRow("a7", "妈妈", "生日", "三月十二", 0, 0.1, NOW - DAY * 400); // age 衰减后可能 ≤0.05
            rows.add(neg);
            for (int lim : new int[]{5, 1, 0, 25}) {
                a.put(c("rank").put("ms", NOW).put("limit", lim).put("q", qJ(qa).toString())
                        .put("rows", rowsToJson(rows))
                        .put("out", hitsOut(Recall.rank(rows, qa, NOW, lim)).toString()));
            }
            a.put(c("rank").put("ms", NOW).put("limit", 5).put("q", "null")
                    .put("rows", rowsToJson(rows)).put("out", hitsOut(Recall.rank(rows, null, NOW, 5)).toString()));
            a.put(c("rank").put("ms", NOW).put("limit", 5).put("q", qJ(qa).toString())
                    .put("rows", JSONObject.NULL)
                    .put("out", hitsOut(Recall.rank(null, qa, NOW, 5)).toString()));
        }

        // ---- fallback：trust/7 天/exact=false/上限 ----
        {
            java.util.List<FactLogic.Row> fb = new java.util.ArrayList<>();
            fb.add(mkRow("b1", "今天", "天气", "晴", 0, 0.9, NOW - DAY * 2));
            fb.add(mkRow("b2", "昨天", "天气", "雨", 0, 0.8, NOW - DAY * 3));
            fb.add(mkRow("b3", "低信任", "备注", "x", 0, 0.3, NOW - DAY));
            fb.add(mkRow("b4", "很久", "之前", "y", 0, 0.9, NOW - DAY * 30));
            fb.add(mkRow("b5", "零时", "间", "z", 0, 0.9, 0)); // base<=0
            for (int mx : new int[]{2, 0, 99, 1}) {
                a.put(c("fallback").put("ms", NOW).put("max", mx)
                        .put("rows", rowsToJson(fb))
                        .put("out", hitsOut(Recall.fallback(fb, NOW, mx)).toString()));
            }
            a.put(c("fallback").put("ms", NOW).put("max", 2)
                    .put("rows", JSONObject.NULL)
                    .put("out", hitsOut(Recall.fallback(null, NOW, 2)).toString()));
        }
        return a;
    }

    static JSONArray rowsToJson(java.util.List<FactLogic.Row> rows) {
        JSONArray a = new JSONArray();
        for (FactLogic.Row r : rows) a.put(rowJ(r));
        return a;
    }

    static JSONArray copy(JSONArray a) {
        try { return new JSONArray(a.toString()); } catch (Exception e) { throw new RuntimeException(e); }
    }

    static JSONObject c(String call) {
        JSONObject o = new JSONObject();
        o.put("call", call);
        return o;
    }

    /** 构造 messages：role/content 交替。 */
    static JSONArray m(String... kv) {
        JSONArray a = new JSONArray();
        for (int i = 0; i + 1 < kv.length; i += 2) {
            JSONObject o = new JSONObject();
            o.put("role", kv[i]);
            o.put("content", kv[i + 1]);
            a.put(o);
        }
        return a;
    }

    static String s(boolean b) {
        return String.valueOf(b);
    }

    static String n(String x) {
        return x == null ? "null" : x;
    }

    static String md5(String s) throws Exception {
        MessageDigest md = MessageDigest.getInstance("MD5");
        byte[] d = md.digest(s.getBytes(StandardCharsets.UTF_8));
        StringBuilder sb = new StringBuilder();
        for (byte b : d) sb.append(String.format("%02x", b));
        return sb.toString();
    }

    static void write(File f, JSONArray arr) throws Exception {
        FileOutputStream out = new FileOutputStream(f);
        try {
            out.write(arr.toString(2).getBytes(StandardCharsets.UTF_8));
            out.write('\n');
            out.flush();
            out.getFD().sync();
        } finally {
            out.close();
        }
        System.out.println(f.getName() + " cases=" + arr.length());
    }
}
