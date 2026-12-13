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
import java.util.ArrayList;
import java.util.List;

/**
 * BC-4c：工具循环 mock 端点对拍（旧实现侧录制）。
 *
 * 场景脚本 tools/golden/scenarios/loop.json 两侧共用：每个场景给一串按序返回的响应体，
 * 服务端同时记录收到的请求体。跑旧 AgentLoop（真实现）+ 桩 ToolPort，落：
 * listener 事件序列（chunk/reasoning/tool）、done 状态、各轮请求体。
 */
public final class LoopProbe {

    public static void main(String[] args) throws Exception {
        String scenPath = args[0];
        String outDir = args[1];
        new File(outDir).mkdirs();

        String text = new String(Files.readAllBytes(Paths.get(scenPath)), StandardCharsets.UTF_8);
        JSONArray scens = new JSONObject(text).getJSONArray("scenarios");
        JSONArray results = new JSONArray();
        for (int i = 0; i < scens.length(); i++) results.put(runOne(scens.getJSONObject(i)));

        File f = new File(outDir, "loop.json");
        try (Writer w = new OutputStreamWriter(new FileOutputStream(f), StandardCharsets.UTF_8)) {
            w.write(results.toString(2));
            w.write("\n");
        }
        System.out.println("wrote " + f + " scenarios=" + results.length());
    }

    private static JSONObject runOne(JSONObject sc) throws Exception {
        final JSONArray resps = sc.getJSONArray("responses");
        final List<byte[]> bodies = new ArrayList<>();
        final List<String> reqBodies = new ArrayList<>();
        final int[] idx = {0};

        HttpServer srv = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        srv.createContext("/v1/chat/completions", (HttpExchange ex) -> {
            try {
                byte[] req;
                try {
                    req = readAllBytes(ex.getRequestBody());
                } catch (Exception e) {
                    req = new byte[0];
                }
                reqBodies.add(new String(req, StandardCharsets.UTF_8));
                JSONObject cur = resps.optJSONObject(Math.min(idx[0], resps.length() - 1));
                idx[0]++;
                byte[] body = cur.getString("body").getBytes(StandardCharsets.UTF_8);
                int status = cur.optInt("status", 200);
                String ctype = cur.optString("contentType", "text/event-stream");
                ex.getResponseHeaders().set("Content-Type", ctype);
                ex.sendResponseHeaders(status, body.length);
                ex.getResponseBody().write(body);
            } finally {
                ex.close();
            }
        });
        srv.start();
        int port = srv.getAddress().getPort();

        final JSONArray chunks = new JSONArray();
        final JSONArray reasonings = new JSONArray();
        final JSONArray tools = new JSONArray();
        final String[] doneStatus = {"<none>"};
        final String[] doneStats = {"<none>"};
        AgentApi.Listener listener = new AgentApi.Listener() {
            @Override public void onChunk(String t) { chunks.put(t); }
            @Override public void onReasoning(String t) { reasonings.put(t); }
            @Override public void onTool(String t) { tools.put(t); }
            @Override public void onDone(String status, String statsJson) {
                doneStatus[0] = status;
                doneStats[0] = statsJson;
            }
        };

        final JSONArray toolResults = sc.optJSONArray("toolResults");
        final int[] toolIdx = {0};
        AgentPorts.ToolPort toolPort = (name, args) ->
                toolResults == null ? "{\"ok\":true}"
                        : toolResults.optString(Math.min(toolIdx[0]++, toolResults.length() - 1),
                        "{\"ok\":true}");

        AgentSession session = new AgentSession();
        session.beginAttempt();
        try {
            new AgentLoop("http://127.0.0.1:" + port + "/v1/chat/completions",
                    sc.getString("body"), null, session,
                    new HttpLlmPort(), toolPort, null, listener).run();
        } finally {
            srv.stop(0);
        }

        JSONObject o = new JSONObject();
        o.put("name", sc.getString("name"));
        o.put("doneStatus", doneStatus[0]);
        o.put("doneStats", doneStats[0]);
        o.put("chunks", chunks);
        o.put("reasonings", reasonings);
        o.put("tools", tools);
        o.put("requests", new JSONArray(reqBodies));
        return o;
    }

    private static byte[] readAllBytes(InputStream is) throws Exception {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = is.read(buf)) > 0) bo.write(buf, 0, n);
        return bo.toByteArray();
    }
}
