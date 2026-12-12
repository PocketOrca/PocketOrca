package com.dawoer.npullm.memo;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * BC-2e 对拍录制器：旧 RouteLogic（纯函数）+ FactLogic.line（[测] 分层回归）。
 * 输出 route.json，Kotlin 侧 RouteGoldenTest 重放比对。
 */
public final class RouteProbe {

    public static void main(String[] args) throws Exception {
        File outDir = new File(args.length > 0 ? args[0] : "tools/golden/out");
        outDir.mkdirs();
        JSONArray a = new JSONArray();

        a.put(c("consts").put("out",
                RouteLogic.AUTO_CONF + "|" + RouteLogic.INSERT + "|" + RouteLogic.TOUCH + "|"
                        + RouteLogic.REPLACE + "|" + RouteLogic.PROPOSAL + "|"
                        + RouteLogic.TRUST_LLM + "|" + RouteLogic.TRUST_ACCEPTED));

        /* ---------- actFor：四分支矩阵 + 边界 ---------- */
        ExtractLogic.Row hi = row("我", "籍贯", "北京", "事实", 0.9);
        ExtractLogic.Row lo = row("我", "城市", "上海", "事实", 0.5);
        ExtractLogic.Row edge = row("我", "职业", "安卓开发", "事实", 0.7);
        ExtractLogic.Row justBelow = row("我", "职业", "安卓开发", "事实", 0.6999999);
        FactLogic.Row old = fact("我", "城市", "北京", "user", 1.0);

        actCase(a, "无命中高置信", hi, null);
        actCase(a, "无命中低置信", lo, null);
        actCase(a, "无命中 conf=0.7 边界", edge, null);
        actCase(a, "无命中 conf<0.7", justBelow, null);
        actCase(a, "命中值相同", row("我", "城市", "北京", "事实", 0.8), old);
        actCase(a, "命中值不同高置信", row("我", "城市", "上海", "事实", 0.85), old);
        actCase(a, "命中值不同低置信", lo, old);
        actCase(a, "命中值不同 conf=0.7", row("我", "城市", "上海", "事实", 0.7), old);
        actCase(a, "row=null", null, old);
        actCase(a, "row=null hit=null", null, null);

        /* Norm 归一后判定：大小写 / 全角 / 尾标点 */
        FactLogic.Row en = fact("我", "英文名", "Raymond", "user", 1.0);
        actCase(a, "大小写差异", row("我", "英文名", "raymond", "事实", 0.9), en);
        actCase(a, "全角差异", row("我", "英文名", "Ｒａｙｍｏｎｄ", "事实", 0.9), en);
        actCase(a, "尾标点差异", row("我", "英文名", "raymond。", "事实", 0.9), en);
        actCase(a, "空白差异", row("我", "英文名", "  raymond  ", "事实", 0.9), en);
        actCase(a, "值空 vs 值", row("我", "英文名", "", "事实", 0.9), fact("我", "英文名", "Raymond", "user", 1.0));

        /* ---------- findHit ---------- */
        List<FactLogic.Row> actives = new ArrayList<>();
        actives.add(old);
        actives.add(en);
        actives.add(null);
        hitCase(a, "命中第一条", row("我", "城市", "x", "事实", 0.9), actives, "row");
        hitCase(a, "命中第二条（ent/pred 精确）", row("我", "英文名", "x", "事实", 0.9), actives, "row");
        hitCase(a, "ent 不同不命中", row("妈妈", "城市", "x", "事实", 0.9), actives, "row");
        hitCase(a, "pred 不同不命中", row("我", "城市2", "x", "事实", 0.9), actives, "row");
        hitCase(a, "actives=null", row("我", "城市", "x", "事实", 0.9), null, "row");
        hitCase(a, "row=null", null, actives, "row");

        /* ---------- route 批量 ---------- */
        List<ExtractLogic.Row> rows = new ArrayList<>();
        rows.add(hi);
        rows.add(row("我", "城市", "北京", "事实", 0.8));
        rows.add(row("我", "城市", "上海", "事实", 0.85));
        rows.add(lo);
        List<RouteLogic.Action> acts = RouteLogic.route(rows, actives);
        JSONArray actsJson = new JSONArray();
        for (RouteLogic.Action act : acts) {
            actsJson.put(new JSONObject().put("act", act.act)
                    .put("ent", act.row.ent).put("pred", act.row.pred).put("val", act.row.val)
                    .put("hitPred", act.hit == null ? JSONObject.NULL : act.hit.pred)
                    .put("hitVal", act.hit == null ? JSONObject.NULL : act.hit.val));
        }
        a.put(c("route").put("note", "4 行批量").put("rows", rowsJson(rows)).put("actives", activesJson(actives))
                .put("out", actsJson));
        a.put(c("route").put("note", "rows=null").put("rows", JSONObject.NULL).put("actives", activesJson(actives))
                .put("out", new JSONArray()));

        /* ---------- FactLogic.line 来源分层（vc240 P–T 回归） ---------- */
        FactLogic.Row llmLo = new FactLogic.Row();
        llmLo.ent = "我"; llmLo.pred = "城市"; llmLo.val = "北京";
        llmLo.kind = "fact"; llmLo.src = "llm"; llmLo.trust = 0.65;
        lineCase(a, llmLo, null);
        lineCase(a, llmLo, "确");
        FactLogic.Row llmHi = new FactLogic.Row();
        llmHi.ent = "我"; llmHi.pred = "城市"; llmHi.val = "北京";
        llmHi.kind = "fact"; llmHi.src = "llm"; llmHi.trust = 0.85;
        lineCase(a, llmHi, null);
        FactLogic.Row userLo = new FactLogic.Row();
        userLo.ent = "我"; userLo.pred = "城市"; userLo.val = "北京";
        userLo.kind = "fact"; userLo.src = "user"; userLo.trust = 0.5;
        lineCase(a, userLo, null);
        lineCase(a, llmLo, "可能");

        File f = new File(outDir, "route.json");
        try (FileOutputStream fo = new FileOutputStream(f)) {
            fo.write(a.toString(2).getBytes(StandardCharsets.UTF_8));
        }
        System.out.println("route golden (" + a.length() + " cases) -> " + f.getAbsolutePath());
    }

    static JSONObject c(String call) {
        return new JSONObject().put("call", call);
    }

    static ExtractLogic.Row row(String ent, String pred, String val, String cat, double conf) {
        return new ExtractLogic.Row(ent, pred, val, cat, conf);
    }

    static FactLogic.Row fact(String ent, String pred, String val, String src, double trust) {
        FactLogic.Row r = new FactLogic.Row();
        r.ent = ent; r.pred = pred; r.val = val; r.src = src; r.trust = trust;
        return r;
    }

    static void actCase(JSONArray a, String note, ExtractLogic.Row row, FactLogic.Row hit) {
        a.put(c("actFor").put("note", note)
                .put("row", row == null ? JSONObject.NULL : rowJson(row))
                .put("hit", hit == null ? JSONObject.NULL : factJson(hit))
                .put("out", RouteLogic.actFor(row, hit)));
    }

    static void hitCase(JSONArray a, String note, ExtractLogic.Row row, List<FactLogic.Row> actives, String mode) {
        FactLogic.Row h = RouteLogic.findHit(row, actives);
        a.put(c("findHit").put("note", note)
                .put("row", row == null ? JSONObject.NULL : rowJson(row))
                .put("actives", activesJson(actives))
                .put("out", h == null ? JSONObject.NULL : h.pred));
    }

    static void lineCase(JSONArray a, FactLogic.Row r, String mark) {
        a.put(c("line").put("src", r.src).put("trust", r.trust).put("mark", mark == null ? JSONObject.NULL : mark)
                .put("out", FactLogic.line(r, mark)));
    }

    static JSONObject rowJson(ExtractLogic.Row r) {
        return new JSONObject().put("ent", r.ent).put("pred", r.pred).put("val", r.val)
                .put("cat", r.cat).put("conf", r.conf);
    }

    static JSONObject factJson(FactLogic.Row r) {
        return new JSONObject().put("ent", r.ent).put("pred", r.pred).put("val", r.val)
                .put("src", r.src).put("trust", r.trust);
    }

    static JSONArray rowsJson(List<ExtractLogic.Row> rs) {
        JSONArray arr = new JSONArray();
        if (rs == null) return arr;
        for (ExtractLogic.Row r : rs) arr.put(r == null ? JSONObject.NULL : rowJson(r));
        return arr;
    }

    static JSONArray activesJson(List<FactLogic.Row> actives) {
        JSONArray arr = new JSONArray();
        if (actives == null) return arr;
        for (FactLogic.Row r : actives) arr.put(r == null ? JSONObject.NULL : factJson(r));
        return arr;
    }
}
