package com.wuwu.dafeizhu;

import android.content.Context;
import android.util.Log;

import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 手机侧本地服务，只绑 loopback：
 *
 *   POST /call          DSH 插件（dsh-tool-phone）操作手机屏幕，x-dfz-token 校验
 *   GET  /panel         Agent2API 管理面板（assets/a2a/index.html）
 *   GET  /a2a/...       反代到手机本地网关 127.0.0.1:3065，自动注入 Bearer key
 *   POST /panel/model   把选中的模型写成 DSH 默认模型
 *   POST /panel/restart 重启 DSH 让新配置生效
 *
 * /panel 与 /a2a/* 用同一个 token（URL 里的 k 或 x-dfz-token 头），别的 App 摸不到。
 */
public class PhoneServer {
    private static final String TAG = "dafeizhu-phone";
    private static final ExecutorService workers = Executors.newFixedThreadPool(4);
    /** 本机桥请求体上限：避免按未校验的 Content-Length 直接分配大数组。 */
    private static final int MAX_BODY = 2 * 1024 * 1024;
    private static final String A2A_BASE = "http://127.0.0.1:3065";

    private static ServerSocket ss;
    private static int port = 0;
    private static String token = "";
    private static volatile boolean running = false;
    private static String a2aKeyCache = null;

    /** 起服务（幂等），返回实际端口；0 表示没起来。必须在起 rootfs 之前调用。 */
    public static synchronized int start(Context ctx) {
        if (running && port > 0) return port;
        try {
            ss = new ServerSocket(0, 24, InetAddress.getByName("127.0.0.1"));
            port = ss.getLocalPort();
            byte[] b = new byte[16];
            new SecureRandom().nextBytes(b);
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < b.length; i++) sb.append(String.format("%02x", b[i] & 0xff));
            token = sb.toString();
            running = true;
            final Context app = ctx.getApplicationContext();
            Thread t = new Thread(new Runnable() {
                @Override public void run() {
                    while (running) {
                        try {
                            final Socket s = ss.accept();
                            workers.execute(new Runnable() {
                                @Override public void run() { handle(app, s); }
                            });
                        } catch (Throwable e) {
                            if (running) Log.w(TAG, "accept: " + e);
                        }
                    }
                }
            }, "dfz-phone-http");
            t.setDaemon(true);
            t.start();
            Log.i(TAG, "bridge 127.0.0.1:" + port + " token=" + token);
            return port;
        } catch (Throwable e) {
            Log.e(TAG, "start failed: " + e);
            port = 0;
            return 0;
        }
    }

    public static String token() { return token; }

    public static int portNo() { return port; }

    private static void handle(Context ctx, Socket s) {
        try {
            s.setSoTimeout(120000);
            s.setTcpNoDelay(true);
            InputStream in = new BufferedInputStream(s.getInputStream());
            OutputStream out = s.getOutputStream();

            String reqLine = readLine(in);
            if (reqLine == null || reqLine.length() == 0) { close(s); return; }
            String[] parts = reqLine.split(" ");
            String method = parts.length > 0 ? parts[0] : "";
            String fullPath = parts.length > 1 ? parts[1] : "";

            int len = 0;
            String tok = "";
            while (true) {
                String line = readLine(in);
                if (line == null || line.length() == 0) break;
                int c = line.indexOf(':');
                if (c < 0) continue;
                String k = line.substring(0, c).trim().toLowerCase();
                String v = line.substring(c + 1).trim();
                if ("content-length".equals(k)) {
                    try {
                        int n = Integer.parseInt(v);
                        // 负值/超限一律判非法：不能拿声明值直接开数组
                        len = (n < 0 || n > MAX_BODY) ? -1 : n;
                    } catch (Throwable ignored) { len = -1; }
                } else if ("x-dfz-token".equals(k)) {
                    tok = v;
                }
            }

            if (len < 0) { close(s); return; }
            String body = "";
            if (len > 0) {
                java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream(Math.min(len, 8192));
                byte[] buf = new byte[8192];
                int got = 0;
                while (got < len) {
                    int n = in.read(buf, 0, Math.min(buf.length, len - got));
                    if (n <= 0) break;
                    got += n;
                    if (got > MAX_BODY) { close(s); return; }
                    bo.write(buf, 0, n);
                }
                body = new String(bo.toByteArray(), StandardCharsets.UTF_8);
            }

            String path = fullPath;
            String query = "";
            int qi = fullPath.indexOf('?');
            if (qi >= 0) {
                path = fullPath.substring(0, qi);
                query = fullPath.substring(qi);
            }
            String qk = param(query, "k");

            if ("GET".equalsIgnoreCase(method) && ("/panel".equals(path) || "/panel/".equals(path))) {
                if (!auth(tok, qk)) { writeText(out, 403, "forbidden"); close(s); return; }
                writeBytes(out, 200, "text/html; charset=utf-8", readAsset(ctx, "a2a/index.html"));
            } else if ("GET".equalsIgnoreCase(method) && "/panel/state".equals(path)) {
                if (!auth(tok, qk)) { writeText(out, 403, "forbidden"); close(s); return; }
                DshRuntime rt = DshRuntime.get(ctx);
                JSONObject st = new JSONObject();
                try {
                    st.put("defaultModel", rt.defaultModel());
                    st.put("dshRunning", rt.isRunning());
                    st.put("a2aPort", 3065);
                } catch (Throwable ignored) { }
                writeText(out, 200, st.toString());
            } else if ("POST".equalsIgnoreCase(method) && "/panel/model".equals(path)) {
                if (!auth(tok, qk)) { writeText(out, 403, "forbidden"); close(s); return; }
                String model = "";
                String mname = "";
                long mctx = 0;
                try {
                    JSONObject o = new JSONObject(body.length() == 0 ? "{}" : body);
                    model = o.optString("model", "");
                    mname = o.optString("name", "");
                    mctx = o.optLong("ctx", 0);
                } catch (Throwable ignored) { }
                DshRuntime rt = DshRuntime.get(ctx);
                boolean ok = model.length() > 0
                        && rt.ensureModel(model, mname, mctx)
                        && rt.setDefaultModel(model);
                writeText(out, 200, ok ? "{\"ok\":true}" : "{\"ok\":false,\"err\":\"write failed\"}");
            } else if ("POST".equalsIgnoreCase(method) && "/panel/restart".equals(path)) {
                if (!auth(tok, qk)) { writeText(out, 403, "forbidden"); close(s); return; }
                DshRuntime.get(ctx).restart();
                writeText(out, 200, "{\"ok\":true}");
            } else if (path.startsWith("/a2a/")) {
                if (!auth(tok, qk)) { writeText(out, 403, "forbidden"); close(s); return; }
                proxy(ctx, out, method, path.substring(4) + query, body, tok, qk);
            } else if ("POST".equalsIgnoreCase(method) && path.indexOf("/call") == 0) {
                if (token.length() > 0 && !token.equals(tok)) {
                    writeText(out, 200, "{\"ok\":false,\"err\":\"bad token\"}");
                    close(s);
                    return;
                }
                String m;
                String a;
                try {
                    JSONObject o = new JSONObject(body.length() == 0 ? "{}" : body);
                    m = o.optString("method", "");
                    JSONObject args = o.optJSONObject("args");
                    a = args == null ? "{}" : args.toString();
                } catch (Throwable e) {
                    writeText(out, 200, "{\"ok\":false,\"err\":\"bad body\"}");
                    close(s);
                    return;
                }
                JSONObject r = PhoneAgent.handle(ctx, m, a);
                JSONObject wrap = new JSONObject();
                try { wrap.put("ok", true); wrap.put("data", r); } catch (Throwable ignored) { }
                writeText(out, 200, wrap.toString());
            } else {
                writeText(out, 404, "{\"ok\":false,\"err\":\"not found\"}");
            }
            close(s);
        } catch (Throwable e) {
            Log.w(TAG, "handle: " + e);
            close(s);
        }
    }

    /** 把 /a2a/xxx 原样转给本地网关，并注入 key。 */
    private static void proxy(Context ctx, OutputStream out, String method, String target,
                              String body, String tok, String qk) {
        HttpURLConnection c = null;
        try {
            URL u = new URL(A2A_BASE + (target.length() == 0 ? "/" : target));
            c = (HttpURLConnection) u.openConnection();
            c.setRequestMethod(method);
            c.setConnectTimeout(4000);
            c.setReadTimeout(180000);
            String key = a2aKey(ctx);
            if (key.length() > 0) c.setRequestProperty("Authorization", "Bearer " + key);
            c.setRequestProperty("Accept", "application/json");
            if (body != null && body.length() > 0 && !"GET".equalsIgnoreCase(method)) {
                c.setDoOutput(true);
                c.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                byte[] b = body.getBytes(StandardCharsets.UTF_8);
                c.setFixedLengthStreamingMode(b.length);
                OutputStream o = c.getOutputStream();
                o.write(b);
                o.flush();
                o.close();
            }
            int code = c.getResponseCode();
            InputStream is = code >= 400 ? c.getErrorStream() : c.getInputStream();
            byte[] data = readAll(is);
            writeBytes(out, code, "application/json; charset=utf-8", data);
        } catch (Throwable e) {
            String msg = "{\"error\":{\"message\":\"" + String.valueOf(e).replace("\"", "'") + "\"}}";
            writeText(out, 502, msg);
        } finally {
            if (c != null) try { c.disconnect(); } catch (Throwable ignored) { }
        }
    }

    private static boolean auth(String tok, String qk) {
        if (token.length() == 0) return true;
        return token.equals(tok) || token.equals(qk);
    }

    private static String param(String query, String name) {
        if (query == null || query.length() == 0) return "";
        String q = query.startsWith("?") ? query.substring(1) : query;
        String[] parts = q.split("&");
        for (int i = 0; i < parts.length; i++) {
            int e = parts[i].indexOf('=');
            if (e > 0 && name.equals(parts[i].substring(0, e))) return parts[i].substring(e + 1);
        }
        return "";
    }

    /** 网关 key，从 assets 里读一次。 */
    private static synchronized String a2aKey(Context ctx) {
        if (a2aKeyCache != null) return a2aKeyCache;
        try {
            a2aKeyCache = new String(readAsset(ctx, "agent2api/key.txt"), StandardCharsets.UTF_8).trim();
        } catch (Throwable e) {
            a2aKeyCache = "";
        }
        return a2aKeyCache;
    }

    private static byte[] readAsset(Context ctx, String name) throws Exception {
        InputStream in = ctx.getAssets().open(name);
        try {
            return readAll(in);
        } finally {
            try { in.close(); } catch (Throwable ignored) { }
        }
    }

    private static byte[] readAll(InputStream in) throws Exception {
        if (in == null) return new byte[0];
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
        return bo.toByteArray();
    }

    private static void writeText(OutputStream out, int code, String text) {
        try {
            writeBytes(out, code, "application/json; charset=utf-8", text.getBytes(StandardCharsets.UTF_8));
        } catch (Throwable ignored) { }
    }

    private static void writeBytes(OutputStream out, int code, String type, byte[] b) {
        try {
            String head = "HTTP/1.1 " + code + " " + statusText(code) + "\r\n"
                    + "Content-Type: " + type + "\r\n"
                    + "Content-Length: " + b.length + "\r\n"
                    + "Cache-Control: no-store\r\n"
                    + "Connection: close\r\n\r\n";
            out.write(head.getBytes(StandardCharsets.UTF_8));
            out.write(b);
            out.flush();
        } catch (Throwable ignored) { }
    }

    private static String statusText(int code) {
        if (code == 200) return "OK";
        if (code == 403) return "Forbidden";
        if (code == 404) return "Not Found";
        if (code == 502) return "Bad Gateway";
        return "Status";
    }

    private static String readLine(InputStream in) throws Exception {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        int c;
        while ((c = in.read()) != -1) {
            if (c == '\n') break;
            if (c != '\r') bo.write(c);
            if (bo.size() > 8192) break;
        }
        if (c == -1 && bo.size() == 0) return null;
        return new String(bo.toByteArray(), StandardCharsets.UTF_8);
    }

    private static void close(Socket s) {
        try { s.close(); } catch (Throwable ignored) { }
    }
}
