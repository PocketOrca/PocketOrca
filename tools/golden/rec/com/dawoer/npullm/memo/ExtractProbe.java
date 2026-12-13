package com.dawoer.npullm.memo;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * BC-2d 对拍录制器：直接跑旧 ExtractLogic（纯函数、零 android 依赖），
 * 把「调用 + 输入 + 输出」逐条落 JSON，Kotlin 侧重放比对。
 *
 * 约定：call/inputs/out；parse 结构化输出存 rows(JSON 串)/dropped/failed/errKind
 * （errKind 是分类而非原文：异常类名来自 org.json，common 层无法复刻，见台账偏差）。
 *
 * 运行：-Duser.timezone=Asia/Shanghai -Dfile.encoding=UTF-8
 */
public final class ExtractProbe {

    static final long NOW = 1797037200000L; // 2025-12-12T09:00:00+08:00

    public static void main(String[] args) throws Exception {
        File outDir = new File(args.length > 0 ? args[0] : "tools/golden/out");
        outDir.mkdirs();
        JSONArray a = new JSONArray();

        a.put(c("sysMd5").put("out", md5(ExtractLogic.SYS)));
        a.put(c("consts").put("out",
                ExtractLogic.MAX_INPUT_CHARS + "|" + ExtractLogic.HEAD_CHARS + "|" + ExtractLogic.TAIL_CHARS
                        + "|" + ExtractLogic.MAX_VAL_CHARS + "|" + ExtractLogic.MIN_CONF + "|" + ExtractLogic.DEFAULT_CONF));

        /* ---------- clipInput ---------- */
        a.put(c("clipInput").put("user", "我在北京").put("reply", "好的").put("out", ExtractLogic.clipInput("我在北京", "好的")));
        a.put(c("clipInput").put("user", JSONObject.NULL).put("reply", JSONObject.NULL).put("out", ExtractLogic.clipInput(null, null)));
        a.put(c("clipInput").put("user", "  空格包着  ").put("reply", "\t制表\n").put("out", ExtractLogic.clipInput("  空格包着  ", "\t制表\n")));
        a.put(c("clipInput").put("user", "　全角　").put("reply", "").put("out", ExtractLogic.clipInput("　全角　", "")));
        // 边界：恰好 2000 不截断，2001 截断
        // all 长度 = 4("【用户】") + u + 5("\n【助手】") + r；r="短" 时 u=1990 → 恰好 2000
        String u2000 = rep('a', 1990);
        a.put(c("clipInput").put("user", u2000).put("reply", "短").put("out", ExtractLogic.clipInput(u2000, "短")));
        a.put(c("clipInput").put("user", u2000 + "a").put("reply", "短").put("out", ExtractLogic.clipInput(u2000 + "a", "短")));
        a.put(c("clipInput").put("user", rep('中', 1500)).put("reply", rep('回', 900)).put("out", ExtractLogic.clipInput(rep('中', 1500), rep('回', 900))));

        /* ---------- BC-4c：ExtractClient 纯函数（endpoint/body） ---------- */
        a.put(c("extractEndpoint").put("base", "").put("out", ExtractClient.endpoint("")));
        a.put(c("extractEndpoint").put("base", JSONObject.NULL).put("out", ExtractClient.endpoint(null)));
        a.put(c("extractEndpoint").put("base", "  http://127.0.0.1:8080/v1  ").put("out", ExtractClient.endpoint("  http://127.0.0.1:8080/v1  ")));
        a.put(c("extractEndpoint").put("base", "http://127.0.0.1:8080/v1/").put("out", ExtractClient.endpoint("http://127.0.0.1:8080/v1/")));
        a.put(c("extractEndpoint").put("base", "http://x/v1/chat/completions").put("out", ExtractClient.endpoint("http://x/v1/chat/completions")));
        a.put(c("extractBody").put("user", "我住杭州").put("reply", "好的").put("today", "2026-12-13")
                .put("out", ExtractClient.body("我住杭州", "好的", "2026-12-13")));
        a.put(c("extractBody").put("user", "").put("reply", "").put("today", "")
                .put("out", ExtractClient.body("", "", "")));
        a.put(c("extractBody").put("user", "只有用户这句").put("reply", JSONObject.NULL).put("today", JSONObject.NULL)
                .put("out", ExtractClient.body("只有用户这句", null, null)));

        /* ---------- buildPrompt ---------- */
        a.put(c("buildPrompt").put("user", "我养了一只叫豆豆的猫").put("reply", "真好，猫多大了").put("today", "12-08")
                .put("out", ExtractLogic.buildPrompt("我养了一只叫豆豆的猫", "真好，猫多大了", "12-08")));
        a.put(c("buildPrompt").put("user", "你好").put("reply", "你好").put("today", JSONObject.NULL)
                .put("out", ExtractLogic.buildPrompt("你好", "你好", null)));
        a.put(c("buildPrompt").put("user", " 今天天气不错 ").put("reply", "嗯").put("today", " 2025-12-12 ")
                .put("out", ExtractLogic.buildPrompt(" 今天天气不错 ", "嗯", " 2025-12-12 ")));
        a.put(c("buildPrompt").put("user", rep('长', 2500)).put("reply", "好").put("today", "12-12")
                .put("out", ExtractLogic.buildPrompt(rep('长', 2500), "好", "12-12")));

        /* ---------- stripFence ---------- */
        String[] fences = {
                "```json\n[{\"ent\":\"我\"}]\n```",
                "```JSON\n[]\n```",
                "```\n[]\n```",
                "  ```json [] ```  ",
                "[]",
                "   ",
                null,
        };
        for (String f : fences) {
            a.put(c("stripFence").put("in", f == null ? JSONObject.NULL : f).put("out", ExtractLogic.stripFence(f)));
        }

        /* ---------- parse ---------- */
        parseCase(a, "```json\n[{\"ent\":\"我\",\"pred\":\"宠物\",\"val\":\"猫，叫豆豆\",\"cat\":\"事实\",\"conf\":0.9}]\n```");
        parseCase(a, "[]");
        parseCase(a, "我不记得了");
        parseCase(a, "[{\"ent\":\"我\",]");
        parseCase(a, "");
        parseCase(a, null);
        parseCase(a, "  \n\t ");
        parseCase(a, "[{\"ent\":\"我\",\"pred\":\"名字\",\"val\":\"张三\",\"cat\":\"事实\",\"conf\":0.9},"
                + "{\"ent\":\"我\",\"pred\":\"x\"},{\"ent\":\"\",\"pred\":\"\",\"val\":\"孤值\"},"
                + "{\"ent\":\"我\",\"pred\":\"y\",\"val\":\"低置信\",\"conf\":0.2},\"不是对象\",7,null]");
        parseCase(a, "[{\"ent\":\"我\",\"pred\":\"a\",\"val\":\"b\"}]");                    // 缺 conf → 0.6
        parseCase(a, "[{\"ent\":\"我\",\"pred\":\"a\",\"val\":\"b\",\"conf\":\"0.85\"}]");  // 字符串 conf
        parseCase(a, "[{\"ent\":\"我\",\"pred\":\"a\",\"val\":\"b\",\"conf\":\"\"}]");      // 空串 conf → 0.6
        parseCase(a, "[{\"ent\":\"我\",\"pred\":\"a\",\"val\":\"b\",\"conf\":\"abc\"}]");   // 坏串 → 0.6
        parseCase(a, "[{\"ent\":\"我\",\"pred\":\"a\",\"val\":\"b\",\"conf\":1.5}]");       // >1 → 钳到 1
        parseCase(a, "[{\"ent\":\"我\",\"pred\":\"a\",\"val\":\"b\",\"conf\":-0.2}]");      // <0 → drop
        parseCase(a, "[{\"ent\":\"我\",\"pred\":\"a\",\"val\":\"b\",\"conf\":null}]");      // null → 0.6
        parseCase(a, "[{\"ent\":\" 我 \" ,\"pred\":\" a \",\"val\":\" b \",\"cat\":\" 偏好 \",\"conf\":0.7}]"); // 字段 trim
        parseCase(a, "[{\"ent\":\"我\",\"pred\":\"a\",\"val\":\"b\",\"conf\":true}]");      // 布尔 → 0.6
        parseCase(a, "好的，结果如下：[{\"ent\":\"我\",\"pred\":\"a\",\"val\":\"b\",\"conf\":0.8}] 以上。"); // 首[到末]
        parseCase(a, "[{\"ent\":\"我\",\"pred\":\"备注\",\"val\":\"含]右括号和}花括号\",\"conf\":0.8}]"); // 串内括号
        parseCase(a, "```JSON\n[{\"ent\":\"我\",\"pred\":\"a\",\"val\":\"b\",\"conf\":0.8}]\n```\n额外的废话");
        parseCase(a, "[{\"ent\":\"我\",\"pred\":\"籍贯\",\"val\":\"北京\",\"cat\":\"身份\",\"conf\":0.55}]");
        parseCase(a, "[{\"ent\":\"我\",\"pred\":\"a\",\"val\":\"b\",\"conf\":0.3}]");        // 边界 conf=0.3 保留
        // vc245 截断抢救
        parseCase(a, "[{\"ent\":\"我\",\"pred\":\"名字\",\"val\":\"张三\",\"cat\":\"事实\",\"conf\":0.9},"
                + "{\"ent\":\"我\",\"pred\":\"行程\",\"val\":\"下周去北");
        parseCase(a, "[{\"ent\":\"我\"");
        parseCase(a, "[{\"ent\":\"我\",\"pred\":\"a\",\"val\":\"b\"},{\"ent\":\"我\",\"pred\":\"c\",\"va");
        // 旧 org.json 是否宽松（单引号）—— 单独立案
        parseCase(a, "[{'ent':'我','pred':'a','val':'b','conf':0.8}]");

        /* ---------- absolutize ---------- */
        String[] rels = {"明天去北京", "后天交报告", "大后天放假", "昨天没睡好", "今天开始健身",
                "下周去上海", "上周感冒了", "下个月房租到期", "上个月搬的家", "明年换工作", "去年买的车",
                "前天见客户", "今年 30 岁", "明天和后天都忙", "没有时间词"};
        for (String r : rels) {
            a.put(c("absolutize").put("in", r).put("ms", NOW).put("out", ExtractLogic.absolutize(r, NOW)));
        }
        a.put(c("absolutize").put("in", JSONObject.NULL).put("ms", NOW).put("out", ExtractLogic.absolutize(null, NOW)));

        /* ---------- catOf ---------- */
        String[] cats = {"身份", "profile", "个人", "偏好", "pref", "喜欢", "计划", "plan", "安排",
                "事实", "乱写", "", null, " 身份 ", "PROFILE"};
        for (String cat : cats) {
            a.put(c("catOf").put("in", cat == null ? JSONObject.NULL : cat).put("out", ExtractLogic.catOf(cat)));
        }

        /* ---------- clean ---------- */
        cleanCase(a, rows(row("", "", "我喜欢喝美式咖啡", "偏好", 0.8)), "ent/pred 全空→从 val 反推");
        cleanCase(a, rows(row("我", "宠物", "猫，叫豆豆", "事实", 0.9)), "正常");
        cleanCase(a, rows(row("我", "x", rep('长', 80), "事实", 0.9)), "超长 val 截断");
        cleanCase(a, rows(row("", "", "明天去北京", "计划", 0.8)), "相对时间绝对化");
        cleanCase(a, null, "raw=null");
        cleanCase(a, rows(row("我", "a", "   ", "事实", 0.9)), "val 全空白→跳过");
        cleanCase(a, rows(row("我", "", "跑步", "乱类", 0.6)), "pred 空→落 cat");
        cleanCase(a, rows(row(" 张三 ", "", "住北京", "", 0.6)), "ent trim + 空 cat");
        cleanCase(a, rows(new ExtractLogic.Row(null, null, "值", null, 0.5)), "null 字段");

        /* ---------- confStr / toLine / stripConf ---------- */
        double[] confs = {0.9, 0.6, 0.0, 0.295, 0.125, 1.0 / 3.0, 0.005, 0.999, 1.0, 0.7, 0.695, 0.3049999, 0.805};
        for (double cf : confs) {
            a.put(c("confStr").put("conf", cf).put("out", ExtractLogic.confStr(cf)));
        }
        String[] bodies = {
                "- [偏好] 12-08 我喜欢喝美式咖啡 (src:llm) conf=0.80",
                "没有尾巴",
                "... conf=",
                "文末 conf=  ",
                "文末 conf=abc",
                "文末 conf=0.9",
                "文末 conf=0.9 extra",
                "  - [事实] 12-08 值 (src:chat) conf=1.00  ",
                "多处 conf=0.5 再 conf=0.7",
                "",
                null,
        };
        for (String b : bodies) {
            a.put(c("stripConf").put("in", b == null ? JSONObject.NULL : b).put("out", ExtractLogic.stripConf(b)));
        }
        ExtractLogic.Row lineRow = new ExtractLogic.Row("我", "宠物", "猫，叫豆豆", "事实", 0.8);
        a.put(c("toLine").put("ent", "我").put("pred", "宠物").put("val", "猫，叫豆豆").put("cat", "事实").put("conf", 0.8)
                .put("mmdd", "12-08").put("out", ExtractLogic.toLine(lineRow, "12-08")));
        ExtractLogic.Row lineRow2 = new ExtractLogic.Row("我", "", "明天去北京", "计划", 1.0);
        a.put(c("toLine").put("ent", "我").put("pred", "").put("val", "明天去北京").put("cat", "计划").put("conf", 1.0)
                .put("mmdd", JSONObject.NULL).put("out", ExtractLogic.toLine(lineRow2, null)));

        File f = new File(outDir, "extract.json");
        try (FileOutputStream fo = new FileOutputStream(f)) {
            fo.write(a.toString(2).getBytes(StandardCharsets.UTF_8));
        }
        System.out.println("extract golden (" + a.length() + " cases) -> " + f.getAbsolutePath());
    }

    /* ---------------- helpers ---------------- */

    static JSONObject c(String call) {
        return new JSONObject().put("call", call);
    }

    static void parseCase(JSONArray a, String in) {
        ExtractLogic.Parse p = ExtractLogic.parse(in);
        JSONArray rows = new JSONArray();
        for (ExtractLogic.Row r : p.rows) {
            rows.put(new JSONObject().put("ent", r.ent).put("pred", r.pred).put("val", r.val)
                    .put("cat", r.cat).put("conf", r.conf));
        }
        a.put(c("parse").put("in", in == null ? JSONObject.NULL : in)
                .put("rows", rows).put("dropped", p.dropped).put("failed", p.failed())
                .put("errKind", errKind(p.error)));
    }

    static String errKind(String error) {
        if (error == null || error.isEmpty()) return "";
        if (error.startsWith("空回复")) return "empty";
        if (error.contains("没有 JSON 数组")) return "no-array";
        if (error.contains("截断")) return "truncated";
        if (error.startsWith("JSON 解析失败")) return "json-error";
        return "other:" + error;
    }

    static void cleanCase(JSONArray a, List<ExtractLogic.Row> raw, String note) {
        List<ExtractLogic.Row> out = ExtractLogic.clean(raw, NOW);
        a.put(c("clean").put("note", note).put("in", rowsJson(raw)).put("rows", rowsJson(out)));
    }

    static JSONArray rowsJson(List<ExtractLogic.Row> rs) {
        JSONArray a = new JSONArray();
        if (rs == null) return a;
        for (ExtractLogic.Row r : rs) {
            a.put(new JSONObject().put("ent", r.ent).put("pred", r.pred).put("val", r.val)
                    .put("cat", r.cat).put("conf", r.conf));
        }
        return a;
    }

    static List<ExtractLogic.Row> rows(ExtractLogic.Row... rs) {
        List<ExtractLogic.Row> l = new ArrayList<>();
        for (ExtractLogic.Row r : rs) l.add(r);
        return l;
    }

    static ExtractLogic.Row row(String ent, String pred, String val, String cat, double conf) {
        return new ExtractLogic.Row(ent, pred, val, cat, conf);
    }

    static String rep(char ch, int n) {
        StringBuilder sb = new StringBuilder(n);
        for (int i = 0; i < n; i++) sb.append(ch);
        return sb.toString();
    }

    static String md5(String s) throws Exception {
        java.security.MessageDigest d = java.security.MessageDigest.getInstance("MD5");
        byte[] b = d.digest(s.getBytes(StandardCharsets.UTF_8));
        StringBuilder sb = new StringBuilder();
        for (byte x : b) sb.append(String.format("%02x", x));
        return sb.toString();
    }
}
