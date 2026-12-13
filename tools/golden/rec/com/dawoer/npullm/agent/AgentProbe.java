package com.dawoer.npullm.agent;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;

/**
 * BC-4a：C 端口 + D 纯函数内核的 golden 探针。
 *
 * 只调旧 Java 的真实实现（不手写期望值）：ApiBase / CompactLogic / AgentLoop 静态方法 /
 * HttpLlmPort 静态方法 / CompactClient.extractContent。输出 out 一律是字符串，
 * 结构化返回值用 JSON 文本表示，null 用字面量 "null"。
 */
public final class AgentProbe {

    private static final JSONArray CASES = new JSONArray();

    public static void main(String[] args) throws Exception {
        String outDir = args.length > 0 ? args[0] : "out";
        new File(outDir).mkdirs();

        apiBase();
        compact();
        agentStatics();
        sseStatics();

        File f = new File(outDir, "agent.json");
        try (Writer w = new OutputStreamWriter(new FileOutputStream(f), StandardCharsets.UTF_8)) {
            w.write(CASES.toString(2));
            w.write("\n");
        }
        System.out.println("wrote " + f + " cases=" + CASES.length());
    }

    private static void add(String call, String out, JSONObject extra) {
        JSONObject o = new JSONObject();
        try {
            o.put("call", call);
            if (extra != null) {
                java.util.Iterator<String> it = extra.keys();
                while (it.hasNext()) {
                    String k = it.next();
                    o.put(k, extra.get(k));
                }
            }
            o.put("out", out == null ? "null" : out);
        } catch (Throwable ignored) { }
        CASES.put(o);
    }

    private static JSONObject in(String key, Object v) {
        JSONObject o = new JSONObject();
        try { o.put(key, v); } catch (Throwable ignored) { }
        return o;
    }

    private static JSONObject in2(String k1, Object v1, String k2, Object v2) {
        JSONObject o = in(k1, v1);
        try { o.put(k2, v2); } catch (Throwable ignored) { }
        return o;
    }

    private static JSONObject in3(String k1, Object v1, String k2, Object v2, String k3, Object v3) {
        JSONObject o = in2(k1, v1, k2, v2);
        try { o.put(k3, v3); } catch (Throwable ignored) { }
        return o;
    }

    // ---------------- ApiBase ----------------

    private static void apiBase() {
        String[] bases = {
                "", " ", "/", "//", "http://127.0.0.1:8080", "http://127.0.0.1:8080/",
                "http://127.0.0.1:8080/v1", "http://127.0.0.1:8080/v1/",
                "http://x/v2", "http://x/v1beta", "http://x/v1beta/", "http://x/v12",
                " https://api.deepseek.com ", "https://api.deepseek.com/chat/completions",
                "1.2.3.4:8080", "http://x/index.php", "http://x/v1/v2", "http://x/V1"
        };
        for (String b : bases) add("norm", ApiBase.norm(b), in("base", b));

        String[] items = {
                "{}",
                "{\"context_length\":4096}",
                "{\"context_window\":8192}",
                "{\"max_model_len\":32768}",
                "{\"max_context_length\":16384}",
                "{\"n_ctx\":2048}",
                "{\"meta\":{\"n_ctx\":6144}}",
                "{\"meta\":{\"context_length\":4097}}",
                "{\"meta\":{},\"n_ctx\":512}",
                "{\"context_length\":0,\"n_ctx\":1024}",
                "{\"context_length\":\"4096\"}",
                "{\"context_length\":-1,\"context_window\":100}",
                "{\"n_ctx_train\":99999}",
                "{\"meta\":null}",
                "{\"context_length\":1.9e3}",
                "{\"context_length\":true}"
        };
        for (String s : items) {
            add("ctxOf", String.valueOf(ApiBase.ctxOf(new JSONObject(s))), in("item", s));
        }
        add("ctxOf", String.valueOf(ApiBase.ctxOf(null)), in("item", "null"));

        String[] bodies = {
                null,
                "",
                "   ",
                "[]",
                "{\"data\":[]}",
                "{\"data\":[{\"id\":\"qwen3\"}]}",
                "{\"data\":[{\"id\":\"qwen3\",\"context_length\":4096}]}",
                "{\"data\":[{\"id\":\"a\"},{\"id\":null},{\"id\":\"null\"},{\"id\":\"\"},{\"context_length\":1}]}",
                "{\"data\":[{\"id\":\"a\",\"meta\":{\"n_ctx\":32768}}]}",
                "{\"data\":\"x\"}",
                "{\"data\":[1,\"s\",null,{\"id\":\"ok\"}]}",
                "not json",
                "{\"data\":[{\"id\":\"a\"}],\"extra\":{\"n\":1}}"
        };
        for (String b : bodies) add("modelsJson", ApiBase.modelsJson(b), in("body", b));

        // 201 条 → 上限 200
        StringBuilder big = new StringBuilder("{\"data\":[");
        for (int i = 0; i < 201; i++) {
            if (i > 0) big.append(',');
            big.append("{\"id\":\"m").append(i).append("\"}");
        }
        big.append("]}");
        add("modelsJsonCount", String.valueOf(new JSONArray(ApiBase.modelsJson(big.toString())).length()),
                in("body", "<201 models>"));

        String[] props = {
                null, "", "x", "{}",
                "{\"default_generation_settings\":{\"n_ctx\":8192}}",
                "{\"n_ctx\":4096}",
                "{\"default_generation_settings\":{\"n_ctx\":0},\"n_ctx\":2048}",
                "{\"default_generation_settings\":null}",
                "{\"default_generation_settings\":{\"n_ctx\":\"777\"}}"
        };
        for (String p : props) add("propsCtx", String.valueOf(ApiBase.propsCtx(p)), in("body", p));

        String[] withCtxIn = {null, "", "[]", "not json", "{\"a\":1}",
                "[{\"id\":\"a\"},{\"id\":\"b\",\"ctx\":100}]",
                "[{\"id\":\"a\",\"ctx\":0},{\"id\":\"b\",\"ctx\":2048}]"};
        int[] ctxs = {0, -5, 4096};
        for (String s : withCtxIn) {
            for (int c : ctxs) {
                add("withCtx", ApiBase.withCtx(s, c), in2("body", s, "ctx", c));
            }
        }

        String[] purls = {"", " ", "/", "http://x", "http://x/", "http://x/v1", "http://x/v1/",
                "http://x/v2", "http://x/v1beta", "https://a.b/v1"};
        for (String p : purls) add("propsUrl", ApiBase.propsUrl(p), in("base", p));
    }

    // ---------------- CompactLogic ----------------

    private static void compact() {
        String[] texts = {"", "你好", "hello", "你好hello", "你好，世界！这是一段中文。",
                "{\"a\":1}", "一二三四五六七八九十", "abcdefghijklmnopqrstuvwxyz", null};
        for (String t : texts) add("estTokens", String.valueOf(CompactLogic.estTokens(t)), in("text", t));

        JSONArray m1 = msgs(
                sys("系统提示"),
                user("你好"), asst("你好，有什么可以帮你"),
                user("今天几号"), asst("今天 12 月 12 日"),
                user("记住我叫大伟"), asst("好的")
        );
        add("estTokensMsgs", String.valueOf(CompactLogic.estTokens(m1)), in("msgs", m1));
        add("estTokensMsgs", String.valueOf(CompactLogic.estTokens((JSONArray) null)), in("msgs", "null"));

        int[][] pcts = {{0, 0}, {0, 1000}, {700, 1000}, {695, 1000}, {45, 100}, {1, 0}, {100, 1}, {3499, 5000}};
        for (int[] p : pcts) {
            add("pct", String.valueOf(CompactLogic.pct(p[0], p[1])), in2("used", p[0], "ctx", p[1]));
            add("needCompact", String.valueOf(CompactLogic.needCompact(p[0], p[1])),
                    in2("used", p[0], "ctx", p[1]));
        }

        JSONArray longChat = longChat();
        add("compact", CompactLogic.compact(m1, "摘要内容").toString(), in2("msgs", m1, "summary", "摘要内容"));
        add("compact", CompactLogic.compact(m1, "").toString(), in2("msgs", m1, "summary", ""));
        add("compact", CompactLogic.compact(m1, "  ").toString(), in2("msgs", m1, "summary", "  "));
        add("compact", CompactLogic.compact(m1, null).toString(), in2("msgs", m1, "summary", "null"));
        add("compact", CompactLogic.compact(null, "s").toString(), in2("msgs", "null", "summary", "s"));
        add("compact", CompactLogic.compact(longChat, " 长会话摘要 ").toString(),
                in2("msgs", longChat, "summary", " 长会话摘要 "));

        // 3 参 compact：预算收敛
        add("compact3", CompactLogic.compact(longChat, "s", 400).toString(),
                in3("msgs", longChat, "summary", "s", "maxTokens", 400));
        add("compact3", CompactLogic.compact(longChat, "s", 0).toString(),
                in3("msgs", longChat, "summary", "s", "maxTokens", 0));
        add("compact3", CompactLogic.compact(m1, "s", 100000).toString(),
                in3("msgs", m1, "summary", "s", "maxTokens", 100000));

        int[] ctxs = {0, -1, 100, 1000, 4096, 8192, 32768};
        for (int c : ctxs) add("summaryBudget", String.valueOf(CompactLogic.summaryBudget(c)), in("ctx", c));

        add("transcript", CompactLogic.transcript(m1), in("msgs", m1));
        add("transcript", CompactLogic.transcript(null), in("msgs", "null"));
        add("transcript", CompactLogic.transcript(longChat), in("msgs", longChat));
        add("transcriptMax", CompactLogic.transcript(m1, 20), in2("msgs", m1, "maxTokens", 20));
        add("transcriptMax", CompactLogic.transcript(longChat, 300), in2("msgs", longChat, "maxTokens", 300));
        add("transcriptMax", CompactLogic.transcript(longChat, 0), in2("msgs", longChat, "maxTokens", 0));

        add("summarySystem", CompactLogic.summarySystem(), null);
        add("summaryMessages", CompactLogic.summaryMessages("原文内容").toString(), in("transcript", "原文内容"));
        add("summaryMessages", CompactLogic.summaryMessages(null).toString(), in("transcript", "null"));
        add("summaryBody", CompactLogic.summaryBody(CompactLogic.summaryMessages("x"), 600).toString(),
                in3("transcript", "x", "maxTokens", 600, "note", ""));
        add("summaryBody", CompactLogic.summaryBody(CompactLogic.summaryMessages("x"), 300).toString(),
                in3("transcript", "x", "maxTokens", 300, "note", ""));

        // ---------------- BC-4c：ExtractClient 纯函数 ----------------
        add("extractEndpoint", com.dawoer.npullm.memo.ExtractClient.endpoint(""), in("base", ""));
        add("extractEndpoint", com.dawoer.npullm.memo.ExtractClient.endpoint(null), in("base", "null"));
        add("extractEndpoint", com.dawoer.npullm.memo.ExtractClient.endpoint("  http://127.0.0.1:8080/v1  "), in("base", "  http://127.0.0.1:8080/v1  "));
        add("extractEndpoint", com.dawoer.npullm.memo.ExtractClient.endpoint("http://127.0.0.1:8080/v1/"), in("base", "http://127.0.0.1:8080/v1/"));
        add("extractEndpoint", com.dawoer.npullm.memo.ExtractClient.endpoint("http://x/v1/chat/completions"), in("base", "http://x/v1/chat/completions"));
        add("extractBody", com.dawoer.npullm.memo.ExtractClient.body("我住杭州", "好的", "2026-12-13"),
                in3("userText", "我住杭州", "replyText", "好的", "today", "2026-12-13"));
        add("extractBody", com.dawoer.npullm.memo.ExtractClient.body("", "", ""),
                in3("userText", "", "replyText", "", "today", ""));
        add("extractBody", com.dawoer.npullm.memo.ExtractClient.body("只有用户这句", null, null),
                in3("userText", "只有用户这句", "replyText", null, "today", null));
    }

    private static JSONArray longChat() {
        JSONArray a = new JSONArray();
        for (int i = 0; i < 12; i++) {
            a.put(user("用户第 " + i + " 轮：请帮我查一下第 " + i + " 天的数据，并记住这个编号。"));
            a.put(asst("助手第 " + i + " 轮：好的，已经记住了编号 " + i + "，接下来还需要什么？"));
        }
        return a;
    }

    // ---------------- AgentLoop 静态 ----------------

    private static void agentStatics() {
        for (int n : new int[]{0, 3, 6, 7, 10}) {
            JSONArray msgs = toolChat(n);
            AgentLoop.compactToolHistory(msgs);
            add("compactToolHistory", msgs.toString(), in("msgs", toolChat(n)));
        }
        JSONArray noTool = new JSONArray();
        noTool.put(user("hi"));
        AgentLoop.compactToolHistory(noTool);
        add("compactToolHistory", noTool.toString(), in("msgs", noTool));

        StringBuilder long3000 = new StringBuilder();
        for (int i = 0; i < 300; i++) long3000.append("0123456789");
        String big = long3000.toString();

        String[][] slim = {
                {"{\"ok\":false,\"error\":\"服务未运行\"}", "sms_list"},
                {"{\"isError\":true,\"content\":[{\"type\":\"text\",\"text\":\"屏幕未点亮\"}]}", "ui_tap"},
                {"{\"isError\":false,\"content\":[{\"type\":\"text\",\"text\":\"第一条\"},{\"type\":\"text\",\"text\":\"第二条\"}]}", "sms_list"},
                {"{\"ok\":true,\"isError\":false,\"content\":[{\"type\":\"image\"}]}", "screenshot"},
                {"{\"ok\":true,\"isError\":false,\"content\":[]}", "x"},
                {"{\"isError\":true}", "x"},
                {big, "notifications_list"},
                {big, "ui_dump"},
                {"纯文本结果", "calc"},
                {"", "calc"},
                {"null", "calc"},
                {"[1,2,3]", "calc"},
                {"  {\"ok\":true}  ", "calc"}
        };
        for (String[] s : slim) {
            add("slimResult", AgentLoop.slimResult(s[0], s[1]), in2("raw", s[0], "tool", s[1]));
        }

        // assembleToolCalls / deltaPiece / reasoningPiece / statsFrom / withAborted
        JSONArray frags1 = new JSONArray();
        frags1.put(tcFrag(0, "call_a", "ui_tap", "{\"x\":"));
        frags1.put(tcFrag(0, null, null, "1}"));
        java.util.List<JSONObject> acc1 = new java.util.ArrayList<>();
        HttpLlmPort.assembleToolCalls(frags1, acc1);
        add("assembleToolCalls", new JSONArray(acc1).toString(), in("frags", frags1));

        JSONArray frags2 = new JSONArray();
        frags2.put(tcFrag(1, "id1", "a", "{}"));
        frags2.put(tcFrag(0, "id0", "b", "{\"k\":1}"));
        frags2.put(tcFrag(1, null, "c", ""));
        java.util.List<JSONObject> acc2 = new java.util.ArrayList<>();
        HttpLlmPort.assembleToolCalls(frags2, acc2);
        add("assembleToolCalls", new JSONArray(acc2).toString(), in("frags", frags2));

        java.util.List<JSONObject> acc3 = new java.util.ArrayList<>();
        HttpLlmPort.assembleToolCalls(null, acc3);
        add("assembleToolCalls", "[]", in("frags", "null"));

        String[] deltas = {"{\"role\":\"assistant\"}", "{\"content\":null}", "{\"content\":\"你好\"}",
                "{\"reasoning_content\":\"think\"}", "{\"content\":\"a\",\"reasoning_content\":\"b\"}",
                "{\"content\":\"\"}", "{\"content\":123}", "{}"};
        for (String d : deltas) {
            JSONObject j = new JSONObject(d);
            add("deltaPiece", HttpLlmPort.deltaPiece(j), in("delta", d));
            add("reasoningPiece", HttpLlmPort.reasoningPiece(j), in("delta", d));
        }
        add("deltaPiece", HttpLlmPort.deltaPiece(null), in("delta", "null"));
        add("reasoningPiece", HttpLlmPort.reasoningPiece(null), in("delta", "null"));

        String[][] stats = {
                {"{\"usage\":{\"completion_tokens\":42}}", "1000", "200"},
                {"{\"usage\":{\"completion_tokens\":42,\"prompt_tokens\":7}}", "1000", "200"},
                {"{\"timings\":{\"predicted_n\":97,\"predicted_ms\":500}}", "8000", "300"},
                {"{\"choices\":[]}", "500", "-1"},
                {"{\"usage\":{}}", "100", "-1"},
                {"{\"usage\":{\"completion_tokens\":1}}", "-5", "-9"},
                {"{\"usage\":{\"completion_tokens\":0}}", "0", "0"},
                {"{\"timings\":{\"prompt_n\":11}}", "10", "-1"},
                {"{\"usage\":{\"completion_tokens\":3},\"timings\":{\"predicted_n\":9,\"prompt_n\":4}}", "50", "20"}
        };
        for (String[] s : stats) {
            JSONObject j = new JSONObject(s[0]);
            long elapsed = Long.parseLong(s[1]);
            long first = Long.parseLong(s[2]);
            JSONObject extra = in("chunk", s[0]);
            extra.put("elapsed", elapsed);
            extra.put("firstTok", first);
            add("statsFrom", HttpLlmPort.statsFrom(j, elapsed, first), extra);
        }
        // 旧实现 statsFrom(null) 直接 NPE（探针实测），null 不构成行为契约 → 不录 golden，
        // Kotlin 侧接受 null 属安全超集（记 BC-4-NOTE）。

        String[][] ab = {
                {"{\"completion_tokens\":1}", "false"},
                {"{\"completion_tokens\":1,\"total_ms\":5}", "true"},
                {"", "true"}, {"null", "true"}, {"{}", "true"}, {"not json", "true"},
                {"{\"aborted\":false}", "true"}
        };
        for (String[] s : ab) {
            add("withAborted", HttpLlmPort.withAborted("null".equals(s[0]) ? null : s[0], Boolean.parseBoolean(s[1])),
                    in2("stats", s[0], "aborted", s[1]));
        }

        // extractContent（CompactClient）
        String[] resps = {
                "{\"choices\":[{\"message\":{\"content\":\"摘要\"}}]}",
                "{\"choices\":[{\"message\":{\"content\":\"  摘要  \"}}]}",
                "{\"choices\":[]}",
                "{\"choices\":[{}]}",
                "{\"choices\":[{\"message\":{\"content\":null}}]}",
                "{\"choices\":[{\"message\":{\"content\":123}}]}",
                "not json",
                ""
        };
        for (String r : resps) {
            String out = CompactClient.extractContent(r);
            add("extractContent", out == null ? "null" : out, in("resp", r));
        }
    }

    private static JSONObject tcFrag(int index, String id, String name, String args) {
        JSONObject o = new JSONObject();
        try {
            o.put("index", index);
            if (id != null) o.put("id", id);
            JSONObject fn = new JSONObject();
            if (name != null) fn.put("name", name);
            if (args != null) fn.put("arguments", args);
            o.put("function", fn);
        } catch (Throwable ignored) { }
        return o;
    }

    private static JSONArray toolChat(int tools) {
        JSONArray a = new JSONArray();
        a.put(user("帮我做点事"));
        for (int i = 0; i < tools; i++) {
            a.put(asst("第 " + i + " 次调用"));
            JSONObject t = new JSONObject();
            try {
                t.put("role", "tool");
                t.put("tool_call_id", "id" + i);
                t.put("content", "结果" + i);
            } catch (Throwable ignored) { }
            a.put(t);
        }
        return a;
    }

    private static JSONObject sys(String c) {
        JSONObject o = new JSONObject();
        try { o.put("role", "system"); o.put("content", c); } catch (Throwable ignored) { }
        return o;
    }

    private static JSONObject user(String c) {
        JSONObject o = new JSONObject();
        try { o.put("role", "user"); o.put("content", c); } catch (Throwable ignored) { }
        return o;
    }

    private static JSONObject asst(String c) {
        JSONObject o = new JSONObject();
        try { o.put("role", "assistant"); o.put("content", c); } catch (Throwable ignored) { }
        return o;
    }

    private static JSONArray msgs(Object... items) {
        JSONArray a = new JSONArray();
        for (Object o : items) a.put(o);
        return a;
    }

    private static void sseStatics() {
        // 见 agentStatics（assembleToolCalls/deltaPiece/... 均来自 HttpLlmPort）
    }
}
