package com.dawoer.npullm.agent;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;

/**
 * BC-4b：假服务端回放的旧实现侧录制。
 *
 * 场景脚本 tools/golden/scenarios/llmport.json 两侧共用：本探针起本机 HttpServer 回放，
 * 跑旧 HttpLlmPort（HttpURLConnection）真实现，把 LlmRound 全字段 + Sink 派发序列落 golden；
 * Kotlin 侧 KtorLlmPort 用同一脚本回放后逐字段比对。
 */
public final class ScenarioProbe {

    public static void main(String[] args) throws Exception {
        String scenPath = args[0];
        String outDir = args[1];
        new File(outDir).mkdirs();

        String text = new String(Files.readAllBytes(Paths.get(scenPath)), StandardCharsets.UTF_8);
        JSONArray scens = new JSONObject(text).getJSONArray("scenarios");
        JSONArray results = new JSONArray();

        for (int i = 0; i < scens.length(); i++) {
            JSONObject sc = scens.getJSONObject(i);
            results.put(runOne(sc));
        }

        File f = new File(outDir, "llmport.json");
        try (Writer w = new OutputStreamWriter(new FileOutputStream(f), StandardCharsets.UTF_8)) {
            w.write(results.toString(2));
            w.write("\n");
        }
        System.out.println("wrote " + f + " scenarios=" + results.length());
    }

    private static JSONObject runOne(JSONObject sc) throws Exception {
        final byte[] body = sc.getString("body").getBytes(StandardCharsets.UTF_8);
        final int status = sc.getInt("status");
        final String ctype = sc.optString("contentType", "text/event-stream");

        HttpServer srv = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        srv.createContext("/v1/chat/completions", (HttpExchange ex) -> {
            try {
                InputStream is = ex.getRequestBody();
                byte[] buf = new byte[4096];
                while (is.read(buf) > 0) { /* 吞掉请求体 */ }
                ex.getResponseHeaders().set("Content-Type", ctype);
                ex.sendResponseHeaders(status, body.length);
                ex.getResponseBody().write(body);
            } finally {
                ex.close();
            }
        });
        srv.start();
        int port = srv.getAddress().getPort();

        JSONObject call0 = sc.getJSONObject("call");
        LlmCall call = new LlmCall(
                "http://127.0.0.1:" + port + "/v1/chat/completions",
                "{\"messages\":[{\"role\":\"user\",\"content\":\"ping\"}]}",
                null,
                call0.getInt("readTimeoutMs"),
                call0.getInt("errClip"),
                call0.getString("logTag"),
                call0.getBoolean("plain"),
                call0.getBoolean("logHttpErrorBody"));

        final JSONArray deltas = new JSONArray();
        final JSONArray reasonings = new JSONArray();
        AgentPorts.Sink sink = new AgentPorts.Sink() {
            @Override public void onDelta(String t) { deltas.put(t); }
            @Override public void onReasoning(String t) { reasonings.put(t); }
        };

        LlmRound r;
        try {
            r = new HttpLlmPort().stream(call, new AgentSession(), sink);
        } finally {
            srv.stop(0);
        }

        JSONObject o = new JSONObject();
        o.put("name", sc.getString("name"));
        o.put("status", r.status);
        o.put("error", r.error == null ? JSONObject.NULL : r.error);
        o.put("content", r.content.toString());
        o.put("reasoning", r.reasoning.toString());
        o.put("pieces", r.pieces);
        o.put("tokens", r.tokens);
        o.put("promptTokens", r.promptTokens);
        o.put("finishReason", r.finishReason == null ? JSONObject.NULL : r.finishReason);
        o.put("statsJson", r.statsJson == null ? JSONObject.NULL : r.statsJson);
        o.put("toolCalls", new JSONArray(r.toolCalls).toString());
        o.put("deltas", deltas);
        o.put("reasonings", reasonings);
        return o;
    }

    private static String readAll(InputStream is) throws Exception {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = is.read(buf)) > 0) bo.write(buf, 0, n);
        return bo.toString("UTF-8");
    }
}
