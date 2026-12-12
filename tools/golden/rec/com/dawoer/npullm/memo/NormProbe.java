package com.dawoer.npullm.memo;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Locale;

/**
 * BC-2a：Norm 平移等价探针。用旧 Java 实现跑一批输入，输出 JSON 供 Kotlin 侧逐条比对。
 * 运行时必须 -Duser.timezone=Asia/Shanghai（旧实现用默认时区，基准即该时区）。
 */
public final class NormProbe {

    private static final JSONArray OUT = new JSONArray();

    private static void rec(String call, String in, Object out) {
        JSONObject o = new JSONObject();
        o.put("call", call);
        o.put("in", in);
        o.put("out", out);
        OUT.put(o);
    }

    public static void main(String[] args) throws Exception {
        for (String s : new String[]{"　ＡＢＣ１２３  ", "  ＡＢＣ１２３  ", "ａｂｃ", "妈妈生日。", "妈妈生日，,！", "", "   ", "张三 "}) {
            rec("text", s, Norm.text(s));
        }
        for (String s : new String[]{"我妈", "我的妈妈", "我的媳妇", "本人", "海康威视", "自定义实体", "", "老妈"}) {
            rec("entity", s, Norm.entity(s));
        }
        for (String s : new String[]{"我妈的生日是哪天", "我爸爸今年几岁", "今天天气怎么样"}) {
            rec("entityIn", s, Norm.entityIn(s));
        }
        for (String s : new String[]{"过生日", "电话", "持有", "生日", "未知谓词"}) {
            rec("predicate", s, Norm.predicate(s));
        }
        for (String s : new String[]{"我想问一下妈妈的生日是哪天", "妈妈的生日日期", "老婆电话多少"}) {
            rec("predicateIn", s, Norm.predicateIn(s));
        }

        long now = ms("2026-12-12 09:00:00");
        for (String s : new String[]{"今天", "今日", "昨天", "前天", "明天", "后天", "大后天",
                "上周", "这周", "本周", "下周", "上个月", "这个月", "下个月",
                "去年", "今年", "明年", "2026-3-12", "03-12",
                "三月十二", "12月6日", "10月1号", "十三月一日", "三月三十二", "不知道哪天"}) {
            rec("date@" + now, s, Norm.date(s, now));
        }
        long m31 = ms("2026-03-31 09:00:00");
        for (String s : new String[]{"上个月", "下个月", "今天"}) {
            rec("date@" + m31, s, Norm.date(s, m31));
        }
        long leap = ms("2024-03-31 09:00:00");
        rec("date@" + leap, "上个月", Norm.date("上个月", leap));

        for (String s : new String[]{"十二", "十", "二十", "三", "6", "百", ""}) {
            rec("cnInt", s, Norm.cnInt(s));
        }

        rec("mmdd", "2026-12-06", Norm.mmdd(ms("2026-12-06 00:00:00")));
        rec("mmdd", "0", Norm.mmdd(0));

        rec("isoToMs", "2026-12-12", Norm.isoToMs("2026-12-12"));
        rec("isoToMs", "bad", Norm.isoToMs("bad"));
        rec("msToIso", String.valueOf(ms("2026-12-12 00:00:00")), Norm.msToIso(ms("2026-12-12 00:00:00")));

        File out = new File(args.length > 0 ? args[0] : "tools/golden/out/norm.json");
        FileOutputStream fos = new FileOutputStream(out);
        try {
            fos.write(OUT.toString(2).getBytes(StandardCharsets.UTF_8));
            fos.write('\n');
            fos.flush();
            fos.getFD().sync();
        } finally {
            fos.close();
        }
        System.out.println("norm probe: " + OUT.length() + " cases -> " + out.getAbsolutePath());
    }

    private static long ms(String s) throws Exception {
        return new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).parse(s).getTime();
    }
}
